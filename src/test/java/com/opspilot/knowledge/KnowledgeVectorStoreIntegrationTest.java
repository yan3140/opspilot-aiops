package com.opspilot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.dto.KnowledgeDocumentImportResult;
import com.opspilot.knowledge.service.KnowledgeDocumentService;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import com.opspilot.knowledge.service.impl.KnowledgeIndexTaskStateService;
import com.opspilot.knowledge.service.impl.KnowledgeIndexTaskWorker;
import com.opspilot.knowledge.repository.KnowledgeDocumentVersionRepository;
import com.opspilot.knowledge.support.KnowledgeChunker;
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
    private JdbcTemplate jdbcTemplate;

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
        new KnowledgeIndexTaskWorker(taskStateService, versionRepository, chunker, vectorStore).process(tasks.getFirst());
        List<KnowledgeCitation> citations = retriever.search("手册\n检查连接池");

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
        assertThat(citations).singleElement().satisfies(citation -> {
            assertThat(citation.documentId()).isEqualTo(imported.documentId());
            assertThat(citation.title()).isEqualTo("手册");
            assertThat(citation.source()).startsWith("upload://").endsWith("/runbook.md");
            assertThat(citation.section()).isEqualTo("手册");
            assertThat(citation.similarity()).isGreaterThanOrEqualTo(0.72);
        });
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
