package com.opspilot.diagnosis.tool.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.DegradationReason;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosisToolTest {

    @Test
    void shouldPassAlertProfileAsStructuredQueryAndPreserveRichRetrievalMetadata() {
        var input = new ToolInput(com.opspilot.diagnosis.support.AgentTestFixtures.profile());
        var capturedQuery = new java.util.concurrent.atomic.AtomicReference<RetrievalQuery>();
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                capturedQuery.set(query);
                return new RetrievalResult(
                    RetrievalMode.AUTO,
                    RetrievalMode.HYBRID,
                    List.of(new com.opspilot.knowledge.core.domain.KnowledgeCitation(
                        "1:version-1:0", "1", "version-1", "Redis manual", "connection pool", "redis.md",
                        "pool exhaustion runbook", 1, 2, 0.91, 0.82, 0.03, 0.03, true,
                        com.opspilot.knowledge.core.retrieval.ExactMatchType.ERROR_CODE
                    )),
                    true,
                    List.of(DegradationReason.CONTEXT_BUDGET_EXCEEDED),
                    18,
                    "trace-knowledge"
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must not fall back to search(String)");
            }
        };

        var knowledge = new KnowledgeSearchTool(retriever, retrievalProperties()).execute(input);

        assertThat(knowledge.status()).isEqualTo(com.opspilot.diagnosis.tool.ToolResult.Status.SUCCEEDED);
        assertThat(capturedQuery.get()).satisfies(query -> {
            assertThat(query.query()).isEqualTo("checkout HighLatency prod");
            assertThat(query.requestedMode()).isEqualTo(RetrievalMode.AUTO);
            assertThat(query.queryContext()).containsEntry("service", "checkout")
                .containsEntry("ruleName", "HighLatency")
                .containsEntry("environment", "prod");
            assertThat(query.contextBudget()).isEqualTo(new ContextBudget(8_192, 1_024, 512));
        });
        assertThat(knowledge.evidence()).singleElement().satisfies(record ->
            assertThat(record.metadata()).containsEntry("requestedMode", "AUTO")
                .containsEntry("selectedMode", "HYBRID")
                .containsEntry("documentVersionId", "version-1")
                .containsEntry("keywordRank", "1")
                .containsEntry("vectorRank", "2")
                .containsEntry("keywordScore", "0.82")
                .containsEntry("vectorSimilarity", "0.91")
                .containsEntry("rrfScore", "0.03")
                .containsEntry("finalScore", "0.03")
                .containsEntry("degraded", "true")
                .containsEntry("degradationReasons", "CONTEXT_BUDGET_EXCEEDED")
                .containsEntry("totalElapsedMillis", "18")
        );
    }

    @Test
    void wrapsMetricLogAndKnowledgeClientsAsToolResults() {
        var input = new ToolInput(com.opspilot.diagnosis.support.AgentTestFixtures.profile());

        var metric = new MetricEvidenceTool(query -> List.of(new EvidenceItem(
            EvidenceItem.SourceType.PROMETHEUS,
            "http-latency-p95",
            query.end(),
            "0.95",
            Map.of("service", query.service())
        ))).execute(input);
        var log = new LogEvidenceTool(query -> List.of(new EvidenceItem(
            EvidenceItem.SourceType.LOKI,
            "service-error-logs",
            query.end(),
            "RedisTimeoutException",
            Map.of("trace", query.traceId())
        ))).execute(input);
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                return new RetrievalResult(
                    RetrievalMode.AUTO,
                    RetrievalMode.FULL_CONTEXT,
                    List.of(new com.opspilot.knowledge.core.domain.KnowledgeCitation(
                        "1:version-1:0", "1", "version-1", "Redis manual", "connection pool", "redis.md",
                        "pool exhaustion runbook", null, null, null, null, null, null, false, null
                    )),
                    false,
                    List.of(),
                    1,
                    query.traceId()
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                return List.of();
            }
        };
        var knowledge = new KnowledgeSearchTool(retriever, retrievalProperties()).execute(input);

        assertThat(metric.evidence()).hasSize(1);
        assertThat(log.evidence()).hasSize(1);
        assertThat(knowledge.evidence()).hasSize(1);
        assertThat(metric.status()).isEqualTo(log.status()).isEqualTo(knowledge.status())
            .isEqualTo(com.opspilot.diagnosis.tool.ToolResult.Status.SUCCEEDED);
    }

    private KnowledgeRetrievalProperties retrievalProperties() {
        return new KnowledgeRetrievalProperties(5, 10, 8_192, 1_024, 512, 60, 1.0, 1.0, 2);
    }
}
