package com.opspilot.diagnosis.tool.impl;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.diagnosis.support.KnowledgeQueryPlanner;
import com.opspilot.knowledge.config.KnowledgeRetrievalProperties;
import com.opspilot.knowledge.core.domain.KnowledgeCitation;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** RAG 知识检索工具，只把知识库引用转成可追踪证据，不让模型自行检索外部资料。 */
@Component
public class KnowledgeSearchTool implements DiagnosisTool {

    public static final String NAME = "knowledge.search";
    private static final String KNOWLEDGE_BASE_ID = "opspilot";

    private final KnowledgeRetriever knowledgeRetriever;
    private final KnowledgeRetrievalProperties retrievalProperties;
    private final KnowledgeQueryPlanner queryPlanner;
    private final com.opspilot.knowledge.core.port.TokenCounter tokenCounter;

    @Autowired
    public KnowledgeSearchTool(
        KnowledgeRetriever knowledgeRetriever,
        KnowledgeRetrievalProperties retrievalProperties,
        KnowledgeQueryPlanner queryPlanner,
        com.opspilot.knowledge.core.port.TokenCounter tokenCounter
    ) {
        this.knowledgeRetriever = knowledgeRetriever;
        this.retrievalProperties = retrievalProperties;
        this.queryPlanner = queryPlanner;
        this.tokenCounter = tokenCounter;
    }

    public KnowledgeSearchTool(KnowledgeRetriever retriever, KnowledgeRetrievalProperties properties,
                               KnowledgeQueryPlanner planner) {
        this(retriever, properties, planner, new com.opspilot.knowledge.support.OpsPilotTokenCounter());
    }

    /** 供不启动 Spring 容器的工具契约测试使用。 */
    public KnowledgeSearchTool(
        KnowledgeRetriever knowledgeRetriever,
        KnowledgeRetrievalProperties retrievalProperties
    ) {
        this(knowledgeRetriever, retrievalProperties, new KnowledgeQueryPlanner());
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public ToolResult execute(ToolInput input) {
        Instant startedAt = Instant.now();
        try {
            var profile = input.alertProfile();
            var executions = new ArrayList<QueryExecution>();
            var failures = new ArrayList<QueryFailure>();
            for (var planned : queryPlanner.plan(input)) {
                try {
                    Map<String, String> queryContext = new LinkedHashMap<>();
                    queryContext.put("service", profile.service());
                    queryContext.put("ruleName", profile.ruleName());
                    queryContext.put("environment", profile.environment());
                    queryContext.put("queryType", planned.type().name());
                    RetrievalResult retrieval = knowledgeRetriever.retrieve(new RetrievalQuery(
                        KNOWLEDGE_BASE_ID,
                        planned.query(),
                        queryContext,
                        Map.of(),
                        planned.mode(),
                        retrievalProperties.topK(),
                        retrievalProperties.candidateK(),
                        new ContextBudget(
                            retrievalProperties.maxInputTokens(),
                            retrievalProperties.reservedOutputTokens(),
                            retrievalProperties.safetyMarginTokens()
                        ),
                        "diagnosis-alert-" + profile.alertId() + "-" + planned.type().name().toLowerCase()
                    ));
                    executions.add(new QueryExecution(planned, retrieval));
                } catch (RuntimeException exception) {
                    failures.add(new QueryFailure(planned.type(), errorMessage(exception)));
                }
            }
            if (executions.isEmpty() && !failures.isEmpty()) {
                return ToolResult.failure(name(), startedAt, Instant.now(), failureSummary(failures));
            }
            var evidence = fuse(executions, failures).stream().map(this::toRecord).toList();
            return ToolResult.success(name(), evidence, startedAt, Instant.now());
        } catch (RuntimeException exception) {
            return ToolResult.failure(name(), startedAt, Instant.now(), exception.getMessage());
        }
    }

    /**
     * 每路检索内部已经完成关键词/向量 RRF；这里再按查询路由做第二层 RRF。
     * 多路共同命中的 chunk 会自然升序，同时用 chunkId 去重，避免重复证据挤占模型上下文。
     */
    private List<FusedCitation> fuse(List<QueryExecution> executions, List<QueryFailure> failures) {
        Map<String, FusionAccumulator> accumulators = new LinkedHashMap<>();
        for (var execution : executions) {
            for (int index = 0; index < execution.result().citations().size(); index++) {
                KnowledgeCitation citation = execution.result().citations().get(index);
                FusionAccumulator accumulator = accumulators.computeIfAbsent(
                    citation.chunkId(), ignored -> new FusionAccumulator(citation, execution.result())
                );
                accumulator.add(execution, index + 1, retrievalProperties.rrfRankConstant());
            }
        }

        FusionContext context = fusionContext(executions, failures);
        var ranked = accumulators.values().stream()
            .map(accumulator -> accumulator.toFusedCitation(context))
            .sorted(Comparator.comparingDouble(FusedCitation::score).reversed()
                .thenComparing(item -> item.citation().chunkId()))
            .toList();
        // 子查询各自满足预算不代表合并后满足；这里再限一次，最终 Agent 还会扣除现场证据。
        return com.opspilot.knowledge.core.retrieval.RankedContextSelector.select(ranked,
            retrievalProperties.maxInputTokens() - retrievalProperties.reservedOutputTokens()
                - retrievalProperties.safetyMarginTokens(),
            retrievalProperties.topK(), retrievalProperties.maxChunksPerDocument(),
            c -> c.citation().chunkId(), c -> c.citation().documentId(), c -> c.citation().content(),
            c -> tokenCounter.countTokens(toRecord(c).toString()) + 8);
    }

    private FusionContext fusionContext(List<QueryExecution> executions, List<QueryFailure> failures) {
        var reasons = new LinkedHashSet<String>();
        var requestedModes = new ArrayList<String>();
        var selectedModes = new ArrayList<String>();
        boolean degraded = !failures.isEmpty();
        long elapsedMillis = 0;
        for (var execution : executions) {
            degraded = degraded || execution.result().degraded();
            execution.result().degradationReasons().forEach(reason -> reasons.add(reason.name()));
            requestedModes.add(execution.plan().type().name() + "=" + execution.result().requestedMode().name());
            selectedModes.add(execution.plan().type().name() + "=" + execution.result().selectedMode().name());
            elapsedMillis += execution.result().totalElapsedMillis();
        }
        if (!failures.isEmpty()) {
            reasons.add("QUERY_FAILED");
        }
        return new FusionContext(
            degraded,
            List.copyOf(reasons),
            failures.stream().map(QueryFailure::type).toList(),
            List.copyOf(requestedModes),
            List.copyOf(selectedModes),
            elapsedMillis
        );
    }

    private EvidenceBundle.EvidenceRecord toRecord(FusedCitation fused) {
        KnowledgeCitation citation = fused.citation();
        RetrievalResult retrieval = fused.representativeResult();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("documentId", citation.documentId());
        metadata.put("documentVersionId", citation.documentVersionId());
        metadata.put("title", citation.title());
        metadata.put("chunkId", citation.chunkId());
        metadata.put("requestedMode", retrieval.requestedMode().name());
        metadata.put("selectedMode", retrieval.selectedMode().name());
        metadata.put("selectionReasons", retrieval.selectionReasons().stream().map(Enum::name)
            .collect(java.util.stream.Collectors.joining(",")));
        metadata.put("degraded", String.valueOf(fused.context().degraded()));
        metadata.put("degradationReasons", String.join(",", fused.context().degradationReasons()));
        metadata.put("totalElapsedMillis", String.valueOf(fused.context().totalElapsedMillis()));
        metadata.put("requestedModes", String.join(",", fused.context().requestedModes()));
        metadata.put("selectedModes", String.join(",", fused.context().selectedModes()));
        metadata.put("failedQueryTypes", fused.context().failedQueryTypes().stream()
            .map(Enum::name)
            .collect(java.util.stream.Collectors.joining(",")));
        metadata.put("queryTypes", fused.queryTypes().stream()
            .map(Enum::name)
            .collect(java.util.stream.Collectors.joining(",")));
        metadata.put("matchedQueryCount", String.valueOf(fused.queryTypes().size()));
        metadata.put("multiQueryRrfScore", String.valueOf(fused.score()));
        metadata.put("exactMatch", String.valueOf(citation.exactMatch()));
        putIfPresent(metadata, "exactType", citation.exactType());
        putIfPresent(metadata, "keywordRank", citation.keywordRank());
        putIfPresent(metadata, "vectorRank", citation.vectorRank());
        putIfPresent(metadata, "vectorSimilarity", citation.vectorSimilarity());
        putIfPresent(metadata, "keywordScore", citation.keywordScore());
        putIfPresent(metadata, "rrfScore", citation.rrfScore());
        putIfPresent(metadata, "finalScore", citation.finalScore());
        return new EvidenceBundle.EvidenceRecord(
            "",
            EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE,
            Instant.now(),
            citation.source() + "#" + citation.section() + ":" + chunkIndex(citation.chunkId()),
            citation.content(),
            metadata
        );
    }

    private void putIfPresent(Map<String, String> metadata, String key, Object value) {
        if (value != null) {
            metadata.put(key, value.toString());
        }
    }

    private int chunkIndex(String chunkId) {
        int separator = chunkId.lastIndexOf(':');
        if (separator < 0 || separator == chunkId.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(chunkId.substring(separator + 1));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private String errorMessage(RuntimeException exception) {
        return exception.getMessage() == null || exception.getMessage().isBlank()
            ? exception.getClass().getSimpleName()
            : exception.getMessage();
    }

    private String failureSummary(List<QueryFailure> failures) {
        return failures.stream()
            .map(failure -> failure.type().name() + ": " + failure.message())
            .collect(java.util.stream.Collectors.joining("; "));
    }

    private record QueryExecution(KnowledgeQueryPlanner.PlannedQuery plan, RetrievalResult result) {
    }

    private record QueryFailure(KnowledgeQueryPlanner.QueryType type, String message) {
    }

    private record FusionContext(
        boolean degraded,
        List<String> degradationReasons,
        List<KnowledgeQueryPlanner.QueryType> failedQueryTypes,
        List<String> requestedModes,
        List<String> selectedModes,
        long totalElapsedMillis
    ) {
    }

    private record FusedCitation(
        KnowledgeCitation citation,
        RetrievalResult representativeResult,
        List<KnowledgeQueryPlanner.QueryType> queryTypes,
        double score,
        FusionContext context
    ) {
    }

    private static final class FusionAccumulator {

        private final KnowledgeCitation citation;
        private final RetrievalResult representativeResult;
        private final LinkedHashSet<KnowledgeQueryPlanner.QueryType> queryTypes = new LinkedHashSet<>();
        private double score;

        private FusionAccumulator(KnowledgeCitation citation, RetrievalResult representativeResult) {
            this.citation = citation;
            this.representativeResult = representativeResult;
        }

        private void add(QueryExecution execution, int rank, int rankConstant) {
            if (queryTypes.add(execution.plan().type())) {
                score += execution.plan().weight() / (rankConstant + rank);
            }
        }

        private FusedCitation toFusedCitation(FusionContext context) {
            return new FusedCitation(citation, representativeResult, List.copyOf(queryTypes), score, context);
        }
    }
}
