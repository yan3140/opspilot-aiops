package com.opspilot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.impl.KnowledgeSearchTool;
import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import com.opspilot.knowledge.service.impl.KnowledgeIndexTaskStateService;
import com.opspilot.knowledge.service.impl.KnowledgeIndexTaskWorker;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.support.KnowledgeChunker;
import com.opspilot.knowledge.support.KnowledgeRetrievalMetrics;
import com.opspilot.knowledge.support.PostgresKeywordRetriever;
import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.support.TestInfrastructureConfiguration;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

@SpringBootTest(properties = {
    "spring.ai.vectorstore.type=pgvector",
    "spring.ai.model.embedding=none",
    "opspilot.knowledge.index-worker.enabled=false"
})
@Import({TestInfrastructureConfiguration.class, KnowledgeVectorStoreIntegrationTest.EmbeddingTestConfiguration.class})
class KnowledgeVectorStoreIntegrationTest {

    @Autowired
    private KnowledgeDocumentService documentService;

    @Autowired
    private KnowledgeRetriever retriever;

    @Autowired
    private KnowledgeIndexTaskStateService taskStateService;

    @Autowired
    private KnowledgeDocumentVersionRepository versionRepository;

    @Autowired
    private KnowledgeChunker chunker;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private PostgresKeywordRetriever keywordRetriever;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private KnowledgeRetrievalMetrics retrievalMetrics;

    @Autowired
    private KnowledgeSearchTool knowledgeSearchTool;

    @Test
    void shouldImportThenIndexIntoRealPgVectorTableAndRetrieveTraceableCitation() {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "runbook.md",
            "text/markdown",
            "# 手册\n检查连接池".getBytes(StandardCharsets.UTF_8)
        );

        KnowledgeDocumentImportResult imported = documentService.importDocument(file);
        assertThat(imported.versionId()).isNotNull();
        assertThat(imported.taskId()).isNotNull();
        assertThat(imported.status()).isEqualTo(com.opspilot.knowledge.core.domain.DocumentVersionStatus.RECEIVED);
        assertThat(imported.chunkCount()).isNull();
        assertThat(jdbcTemplate.queryForObject(
            "select status from knowledge_index_task where id = ?",
            String.class,
            imported.taskId()
        )).isEqualTo("PENDING");
        var tasks = taskStateService.claimAvailable("integration-test", 1);
        assertThat(tasks).hasSize(1);
        new KnowledgeIndexTaskWorker(
            taskStateService, versionRepository, chunker, vectorStore, retrievalMetrics
        ).process(tasks.getFirst());
        var retrieval = retriever.retrieve(new RetrievalQuery(
            "opspilot",
            "手册\n检查连接池",
            java.util.Map.of(),
            java.util.Map.of(),
            RetrievalMode.VECTOR,
            5,
            10,
            new ContextBudget(8_192, 1_024, 512),
            "vector-trace"
        ));
        List<com.opspilot.knowledge.core.domain.KnowledgeCitation> citations = retrieval.citations();

        assertThat(jdbcTemplate.queryForObject(
            "select count(*) from knowledge_chunk where document_id = ? and document_version_id = ? and chunk_index = 0",
            Integer.class,
            imported.documentId(),
            imported.versionId()
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "select current_version_id from knowledge_document where id = ?",
            java.util.UUID.class,
            imported.documentId()
        )).isEqualTo(imported.versionId());
        assertThat(jdbcTemplate.queryForObject(
            "select status from knowledge_document_version where id = ?",
            String.class,
            imported.versionId()
        )).isEqualTo("READY");
        assertThat(retrieval.selectedMode()).isEqualTo(RetrievalMode.VECTOR);
        assertThat(citations).singleElement().satisfies(citation -> {
            assertThat(citation.documentId()).isEqualTo(Long.toString(imported.documentId()));
            assertThat(citation.title()).isEqualTo("手册");
            assertThat(citation.source()).startsWith("upload://").endsWith("/runbook.md");
            assertThat(citation.section()).isEqualTo("手册");
            assertThat(citation.vectorSimilarity()).isGreaterThanOrEqualTo(0.72);
        });
    }

    @Test
    void shouldRetrieveExactErrorCodeFromCurrentKeywordReadyVersion() {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "database-runbook.md",
            "text/markdown",
            "# 数据库连接池\n出现 HIKARI_POOL_EXHAUSTED 时，检查 scoped-connection-leak。".getBytes(StandardCharsets.UTF_8)
        );
        KnowledgeDocumentImportResult imported = documentService.importDocument(file);
        MockMultipartFile outOfScopeFile = new MockMultipartFile(
            "file",
            "other-runbook.md",
            "text/markdown",
            "# 其他服务\nHIKARI_POOL_EXHAUSTED 对应 out-of-scope-runbook。".getBytes(StandardCharsets.UTF_8)
        );
        documentService.importDocument(outOfScopeFile);
        var tasks = taskStateService.claimAvailable("keyword-integration-test", 10);
        assertThat(tasks).hasSize(2);
        KnowledgeIndexTaskWorker worker = new KnowledgeIndexTaskWorker(
            taskStateService, versionRepository, chunker, vectorStore, retrievalMetrics
        );
        tasks.forEach(worker::process);

        RetrievalQuery query = new RetrievalQuery(
            "opspilot",
            "HIKARI_POOL_EXHAUSTED",
            java.util.Map.of("service", "database"),
            java.util.Map.of(),
            RetrievalMode.EXACT,
            5,
            10,
            new ContextBudget(8_192, 1_024, 512),
            "keyword-trace"
        );
        var candidates = keywordRetriever.retrieve(
            query,
            new KnowledgeBaseScope("opspilot", java.util.Set.of(Long.toString(imported.documentId()))),
            10
        );

        assertThat(jdbcTemplate.queryForObject(
            "select keyword_availability from knowledge_document_version where id = ?",
            String.class,
            imported.versionId()
        )).isEqualTo("READY");
        assertThat(candidates).singleElement().satisfies(candidate -> {
            assertThat(candidate.content()).contains("HIKARI_POOL_EXHAUSTED");
            assertThat(candidate.content()).contains("scoped-connection-leak");
            assertThat(candidate.keywordRank()).isEqualTo(1);
            assertThat(candidate.exactMatch()).isTrue();
        });
    }

    @Test
    void shouldReturnFullContextAndRrfRankedHybridCitationsForPublishedDocument() {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "hybrid-runbook.md",
            "text/markdown",
            "# 连接池故障\nHIKARI_POOL_EXHAUSTED 表示连接池耗尽，请检查连接泄漏。".getBytes(StandardCharsets.UTF_8)
        );
        KnowledgeDocumentImportResult imported = documentService.importDocument(file);
        var tasks = taskStateService.claimAvailable("hybrid-integration-test", 10);
        assertThat(tasks).hasSize(1);
        new KnowledgeIndexTaskWorker(
            taskStateService, versionRepository, chunker, vectorStore, retrievalMetrics
        ).process(tasks.getFirst());

        RetrievalQuery fullContextQuery = new RetrievalQuery(
            "opspilot", "连接池故障", java.util.Map.of(),
            java.util.Map.of("documentIds", Long.toString(imported.documentId())), RetrievalMode.FULL_CONTEXT,
            5, 10, new ContextBudget(8_192, 1_024, 512), "full-context-trace"
        );
        var fullContext = retriever.retrieve(fullContextQuery);
        RetrievalQuery hybridQuery = new RetrievalQuery(
            "opspilot", "HIKARI_POOL_EXHAUSTED", java.util.Map.of(), java.util.Map.of(), RetrievalMode.HYBRID,
            5, 10, new ContextBudget(8_192, 1_024, 512), "hybrid-trace"
        );
        var hybrid = retriever.retrieve(hybridQuery);

        assertThat(fullContext.selectedMode()).isEqualTo(RetrievalMode.FULL_CONTEXT);
        assertThat(fullContext.citations()).anySatisfy(citation ->
            assertThat(citation.documentId()).isEqualTo(Long.toString(imported.documentId()))
        );
        assertThat(hybrid.selectedMode()).isEqualTo(RetrievalMode.HYBRID);
        assertThat(hybrid.citations()).isNotEmpty().allSatisfy(citation -> {
            assertThat(citation.rrfScore()).isNotNull();
            assertThat(citation.finalScore()).isEqualTo(citation.rrfScore());
        });
    }

    @Test
    void shouldExposePublishedCitationAndRetrievalFactsToDiagnosisEvidence() {
        MockMultipartFile file = new MockMultipartFile(
            "file",
            "checkout-runbook.md",
            "text/markdown",
            "# Checkout runbook\ncheckout HighLatency prod: High latency investigation starts with connection-pool saturation."
                .getBytes(StandardCharsets.UTF_8)
        );
        KnowledgeDocumentImportResult imported = documentService.importDocument(file);
        var tasks = taskStateService.claimAvailable("diagnosis-tool-integration-test", 10);
        assertThat(tasks).hasSize(1);
        new KnowledgeIndexTaskWorker(
            taskStateService, versionRepository, chunker, vectorStore, retrievalMetrics
        ).process(tasks.getFirst());

        var result = knowledgeSearchTool.execute(
            new ToolInput(com.opspilot.diagnosis.support.AgentTestFixtures.profile())
        );

        assertThat(result.status()).isEqualTo(com.opspilot.diagnosis.tool.ToolResult.Status.SUCCEEDED);
        assertThat(result.evidence()).anySatisfy(record ->
            assertThat(record.metadata()).containsEntry("documentId", Long.toString(imported.documentId()))
                .containsEntry("documentVersionId", imported.versionId().toString())
                .containsEntry("requestedMode", "AUTO")
                .containsEntry("selectedMode", "HYBRID")
                .containsEntry("degraded", "false")
        );
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EmbeddingTestConfiguration {

        @Bean
        EmbeddingModel embeddingModel() {
            return new DeterministicEmbeddingModel();
        }
    }

    /** 测试向量只用于验证落表与相似度链路，不代表真实语义质量。 */
    static class DeterministicEmbeddingModel implements EmbeddingModel {

        private static final int DIMENSIONS = 1536;

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> embeddings = new ArrayList<>();
            for (int index = 0; index < request.getInstructions().size(); index++) {
                embeddings.add(new Embedding(vector(request.getInstructions().get(index)), index));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public int dimensions() {
            return DIMENSIONS;
        }

        private float[] vector(String text) {
            float[] vector = new float[DIMENSIONS];
            for (int index = 0; index < text.length(); index++) {
                vector[Math.floorMod(text.charAt(index) * 31 + index, DIMENSIONS)] += 1.0F;
            }
            double norm = 0.0;
            for (float value : vector) {
                norm += value * value;
            }
            float divisor = (float) Math.sqrt(norm);
            if (divisor > 0) {
                for (int index = 0; index < vector.length; index++) {
                    vector[index] /= divisor;
                }
            }
            return vector;
        }
    }
}
