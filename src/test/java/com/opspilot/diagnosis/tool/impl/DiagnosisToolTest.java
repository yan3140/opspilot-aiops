package com.opspilot.diagnosis.tool.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.DegradationReason;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosisToolTest {

    @Test
    void shouldSearchAlertMetricLogAndCompositeQueriesWhenOperationalEvidenceExists() {
        var profile = com.opspilot.diagnosis.support.AgentTestFixtures.profile();
        Instant observedAt = Instant.parse("2026-06-18T10:15:30Z");
        var metricResult = ToolResult.success("metric.query", List.of(new EvidenceBundle.EvidenceRecord(
            "", EvidenceBundle.EvidenceSource.PROMETHEUS, observedAt, "http-latency-p95",
            "p95 latency 2.8s", Map.of("instance", "checkout-1")
        )), observedAt, observedAt);
        var logResult = ToolResult.success("log.search", List.of(new EvidenceBundle.EvidenceRecord(
            "", EvidenceBundle.EvidenceSource.LOKI, observedAt, "checkout-errors",
            "RedisTimeoutException pool exhausted", Map.of("traceId", "trace-17")
        )), observedAt, observedAt);
        var capturedQueries = new ArrayList<RetrievalQuery>();
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                capturedQueries.add(query);
                return new RetrievalResult(
                    query.requestedMode(), query.requestedMode(), List.of(), false, List.of(), 1, query.traceId()
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must use structured retrieval");
            }
        };

        var result = new KnowledgeSearchTool(retriever, retrievalProperties())
            .execute(new ToolInput(profile, List.of(metricResult, logResult)));

        assertThat(result.status()).isEqualTo(ToolResult.Status.SUCCEEDED);
        assertThat(capturedQueries).hasSize(4);
        assertThat(capturedQueries)
            .extracting(query -> query.queryContext().get("queryType"))
            .containsExactly("ALERT", "METRIC", "LOG", "COMPOSITE");
        assertThat(capturedQueries.get(0).query()).isEqualTo("checkout HighLatency prod");
        assertThat(capturedQueries.get(1).query()).contains("checkout", "http-latency-p95", "p95 latency 2.8s");
        assertThat(capturedQueries.get(2).query()).contains("checkout", "checkout-errors", "RedisTimeoutException");
        assertThat(capturedQueries.get(3).query())
            .contains("HighLatency", "p95 latency 2.8s", "RedisTimeoutException");
        assertThat(capturedQueries)
            .extracting(RetrievalQuery::requestedMode)
            .containsExactly(RetrievalMode.AUTO, RetrievalMode.HYBRID, RetrievalMode.HYBRID, RetrievalMode.HYBRID);
    }

    @Test
    void shouldDeduplicateAndPromoteChunksSupportedByMultipleQueries() {
        var profile = com.opspilot.diagnosis.support.AgentTestFixtures.profile();
        Instant observedAt = Instant.parse("2026-06-18T10:15:30Z");
        var priorResults = List.of(
            ToolResult.success("metric.query", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.PROMETHEUS, observedAt, "latency-p95",
                "p95 latency 2.8s", Map.of()
            )), observedAt, observedAt),
            ToolResult.success("log.search", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.LOKI, observedAt, "checkout-errors",
                "RedisTimeoutException", Map.of()
            )), observedAt, observedAt)
        );
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                String queryType = query.queryContext().get("queryType");
                List<com.opspilot.knowledge.core.domain.KnowledgeCitation> citations = switch (queryType) {
                    case "ALERT" -> List.of(citation("single:version-1:0", "single-doc", "generic runbook"),
                        citation("shared:version-1:0", "shared-doc", "redis timeout runbook"));
                    case "METRIC" -> List.of(citation(
                        "shared:version-1:0", "shared-doc", "redis timeout runbook"));
                    default -> List.of();
                };
                return new RetrievalResult(
                    query.requestedMode(), query.requestedMode(), citations, false, List.of(), 1, query.traceId()
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must use structured retrieval");
            }
        };

        var result = new KnowledgeSearchTool(retriever, retrievalProperties())
            .execute(new ToolInput(profile, priorResults));

        assertThat(result.evidence())
            .extracting(record -> record.metadata().get("chunkId"))
            .containsExactly("shared:version-1:0", "single:version-1:0");
        assertThat(result.evidence().getFirst().metadata())
            .containsEntry("queryTypes", "ALERT,METRIC")
            .containsEntry("matchedQueryCount", "2")
            .containsKey("multiQueryRrfScore");
    }

    @Test
    void shouldPreserveAvailableCitationsWhenOneQueryFails() {
        var profile = com.opspilot.diagnosis.support.AgentTestFixtures.profile();
        Instant observedAt = Instant.parse("2026-06-18T10:15:30Z");
        var priorResults = List.of(
            ToolResult.success("metric.query", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.PROMETHEUS, observedAt, "latency-p95",
                "p95 latency 2.8s", Map.of()
            )), observedAt, observedAt),
            ToolResult.success("log.search", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.LOKI, observedAt, "checkout-errors",
                "RedisTimeoutException", Map.of()
            )), observedAt, observedAt)
        );
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                String queryType = query.queryContext().get("queryType");
                if ("LOG".equals(queryType)) {
                    throw new IllegalStateException("log symptom retrieval timeout");
                }
                var citations = "ALERT".equals(queryType)
                    ? List.of(citation("alert:version-1:0", "alert-doc", "latency runbook"))
                    : List.<com.opspilot.knowledge.core.domain.KnowledgeCitation>of();
                return new RetrievalResult(
                    query.requestedMode(), query.requestedMode(), citations, false, List.of(), 1, query.traceId()
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must use structured retrieval");
            }
        };

        var result = new KnowledgeSearchTool(retriever, retrievalProperties())
            .execute(new ToolInput(profile, priorResults));

        assertThat(result.status()).isEqualTo(ToolResult.Status.SUCCEEDED);
        assertThat(result.evidence()).singleElement().satisfies(record ->
            assertThat(record.metadata())
                .containsEntry("degraded", "true")
                .containsEntry("failedQueryTypes", "LOG")
        );
    }

    @Test
    void shouldFailWithQueryTypesWhenAllQueriesFail() {
        var profile = com.opspilot.diagnosis.support.AgentTestFixtures.profile();
        Instant observedAt = Instant.parse("2026-06-18T10:15:30Z");
        var priorResults = List.of(
            ToolResult.success("metric.query", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.PROMETHEUS, observedAt, "latency-p95", "2.8s", Map.of()
            )), observedAt, observedAt),
            ToolResult.success("log.search", List.of(new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.LOKI, observedAt, "checkout-errors", "timeout", Map.of()
            )), observedAt, observedAt)
        );
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                throw new IllegalStateException("retrieval unavailable");
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must use structured retrieval");
            }
        };

        var result = new KnowledgeSearchTool(retriever, retrievalProperties())
            .execute(new ToolInput(profile, priorResults));

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorMessage()).contains("ALERT", "METRIC", "LOG", "COMPOSITE");
        assertThat(result.evidence()).isEmpty();
    }

    @Test
    void shouldBoundOperationalQueryCountAndLength() {
        var profile = com.opspilot.diagnosis.support.AgentTestFixtures.profile();
        Instant observedAt = Instant.parse("2026-06-18T10:15:30Z");
        String longSymptom = "RedisTimeoutException pool exhausted ".repeat(100);
        var metricEvidence = java.util.stream.IntStream.range(0, 8)
            .mapToObj(index -> new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.PROMETHEUS, observedAt, "metric-" + index,
                longSymptom, Map.of()
            )).toList();
        var logEvidence = java.util.stream.IntStream.range(0, 8)
            .mapToObj(index -> new EvidenceBundle.EvidenceRecord(
                "", EvidenceBundle.EvidenceSource.LOKI, observedAt, "log-" + index,
                longSymptom, Map.of()
            )).toList();
        var capturedQueries = new ArrayList<RetrievalQuery>();
        KnowledgeRetriever retriever = new KnowledgeRetriever() {
            @Override
            public RetrievalResult retrieve(RetrievalQuery query) {
                capturedQueries.add(query);
                return new RetrievalResult(
                    query.requestedMode(), query.requestedMode(), List.of(), false, List.of(), 1, query.traceId()
                );
            }

            @Override
            public List<KnowledgeCitation> search(String query) {
                throw new AssertionError("diagnostic tool must use structured retrieval");
            }
        };

        new KnowledgeSearchTool(retriever, retrievalProperties()).execute(new ToolInput(profile, List.of(
            ToolResult.success("metric.query", metricEvidence, observedAt, observedAt),
            ToolResult.success("log.search", logEvidence, observedAt, observedAt)
        )));

        assertThat(capturedQueries).hasSize(4);
        assertThat(capturedQueries.get(1).query()).hasSizeLessThanOrEqualTo(320);
        assertThat(capturedQueries.get(2).query()).hasSizeLessThanOrEqualTo(320);
        assertThat(capturedQueries.get(3).query()).hasSizeLessThanOrEqualTo(640);
    }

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

    @Test
    void mergedQueriesShareOneBudgetIncludingEvidenceMetadata() {
        var retriever = org.mockito.Mockito.mock(KnowledgeRetriever.class);
        org.mockito.Mockito.when(retriever.retrieve(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            RetrievalQuery query = invocation.getArgument(0);
            String type = query.queryContext().get("queryType");
            return new RetrievalResult(query.requestedMode(), RetrievalMode.HYBRID,
                List.of(citation(type + ":v:0", type, type + "x".repeat(1600))), false, List.of(), 1, query.traceId());
        });
        var prior = ToolResult.success("metric.query",
            List.of(com.opspilot.diagnosis.support.AgentTestFixtures.metric("")), Instant.now(), Instant.now());
        var properties = new KnowledgeRetrievalProperties(5, 10, 4000, 200, 100, 60, 1, 1, 2);
        var tool = new KnowledgeSearchTool(retriever, properties,
            new com.opspilot.diagnosis.support.KnowledgeQueryPlanner(), String::length);

        var result = tool.execute(new ToolInput(com.opspilot.diagnosis.support.AgentTestFixtures.profile(), List.of(prior)));

        assertThat(result.status()).isEqualTo(ToolResult.Status.SUCCEEDED);
        assertThat(result.evidence()).hasSize(1);
        assertThat(result.evidence().stream().mapToLong(e -> e.toString().length() + 8).sum()).isLessThanOrEqualTo(3700);
        assertThat(result.evidence().getFirst().content()).endsWith("x".repeat(1600));
    }

    private com.opspilot.knowledge.core.domain.KnowledgeCitation citation(
        String chunkId,
        String documentId,
        String content
    ) {
        return new com.opspilot.knowledge.core.domain.KnowledgeCitation(
            chunkId, documentId, "version-1", "Runbook", "diagnosis", documentId + ".md",
            content, 1, 1, 0.8, 0.8, 0.03, 0.03, false, null
        );
    }
}
