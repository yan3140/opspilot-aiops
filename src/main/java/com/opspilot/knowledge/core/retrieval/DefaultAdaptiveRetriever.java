package com.opspilot.knowledge.core.retrieval;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.domain.KnowledgeChunk;
import com.opspilot.knowledge.core.domain.KnowledgeCitation;
import com.opspilot.knowledge.core.port.ExactSignalExtractor;
import com.opspilot.knowledge.core.port.FullContextSource;
import com.opspilot.knowledge.core.port.KeywordRetriever;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.port.TokenCounter;
import com.opspilot.knowledge.core.port.VectorRetriever;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 公共自适应路由实现：先使用 Adapter 解析范围和精确信号，再选择全文、精确或混合检索。
 * 具体数据库、搜索客户端和模型调用仍然隐藏在 port 的 Adapter 后面。
 */
public final class DefaultAdaptiveRetriever implements AdaptiveRetriever {

    private final FullContextSource fullContextSource;
    private final KeywordRetriever keywordRetriever;
    private final VectorRetriever vectorRetriever;
    private final KnowledgeScopeResolver scopeResolver;
    private final TokenCounter tokenCounter;
    private final ExactSignalExtractor exactSignalExtractor;
    private final RrfRankFusion.Config rrfConfig;

    public DefaultAdaptiveRetriever(FullContextSource fullContextSource,
                                    KeywordRetriever keywordRetriever,
                                    VectorRetriever vectorRetriever,
                                    KnowledgeScopeResolver scopeResolver,
                                    TokenCounter tokenCounter,
                                    ExactSignalExtractor exactSignalExtractor,
                                    RrfRankFusion.Config rrfConfig) {
        this.fullContextSource = Objects.requireNonNull(fullContextSource, "fullContextSource must not be null");
        this.keywordRetriever = Objects.requireNonNull(keywordRetriever, "keywordRetriever must not be null");
        this.vectorRetriever = Objects.requireNonNull(vectorRetriever, "vectorRetriever must not be null");
        this.scopeResolver = Objects.requireNonNull(scopeResolver, "scopeResolver must not be null");
        this.tokenCounter = Objects.requireNonNull(tokenCounter, "tokenCounter must not be null");
        this.exactSignalExtractor = Objects.requireNonNull(exactSignalExtractor, "exactSignalExtractor must not be null");
        this.rrfConfig = Objects.requireNonNull(rrfConfig, "rrfConfig must not be null");
    }

    @Override
    public RetrievalResult retrieve(RetrievalQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        long startedAt = System.nanoTime();
        KnowledgeBaseScope scope = Objects.requireNonNull(scopeResolver.resolve(query), "resolved scope must not be null");
        List<DegradationReason> reasons = new ArrayList<>();

        RetrievalMode requestedMode = query.requestedMode();
        if (requestedMode == RetrievalMode.FULL_CONTEXT) {
            if (!query.filters().containsKey("documentIds") || query.filters().get("documentIds").isBlank()) {
                throw new IllegalArgumentException("FULL_CONTEXT requires explicit documentIds");
            }
            return fullContextOrFallback(query, scope, reasons, startedAt);
        }
        if (requestedMode == RetrievalMode.EXACT) {
            return exactOrHybrid(query, scope, reasons, startedAt);
        }
        if (requestedMode == RetrievalMode.KEYWORD) {
            return keywordResult(query, scope, RetrievalMode.KEYWORD, reasons, startedAt);
        }
        if (requestedMode == RetrievalMode.VECTOR) {
            return vectorResult(query, scope, reasons, startedAt);
        }
        if (requestedMode == RetrievalMode.AUTO) {
            if (!exactSignalExtractor.extract(query.query()).isEmpty()) {
                return exactOrHybrid(query, scope, reasons, startedAt);
            }
        }
        return hybridResult(query, scope, reasons, startedAt);
    }

    private RetrievalResult exactOrHybrid(RetrievalQuery query, KnowledgeBaseScope scope,
                                          List<DegradationReason> reasons, long startedAt) {
        var signals = exactSignalExtractor.extract(query.query());
        var needles = signals.isEmpty() ? List.of(query.query())
            : signals.stream().map(ExactSignal::value).distinct().toList();
        var matches = new ArrayList<RetrievalCandidate>();
        try {
            for (String needle : needles) {
                var exactQuery = new RetrievalQuery(query.knowledgeBaseId(), needle, query.queryContext(),
                    query.filters(), RetrievalMode.EXACT, query.topK(), query.candidateK(), query.contextBudget(), query.traceId());
                safeList(keywordRetriever.retrieve(exactQuery, scope, query.candidateK())).stream()
                    .filter(RetrievalCandidate::exactMatch).forEach(matches::add);
            }
        } catch (RuntimeException exception) {
            reasons.add(DegradationReason.KEYWORD_UNAVAILABLE);
        }
        if (!matches.isEmpty()) {
            return result(query, RetrievalMode.EXACT, toCitations(matches), reasons, startedAt);
        }
        return withSelection(hybridResult(query, scope, reasons, startedAt), SelectionReason.EXACT_MISS_HYBRID);
    }

    private RetrievalResult fullContextOrFallback(RetrievalQuery query,
                                                   KnowledgeBaseScope scope,
                                                   List<DegradationReason> reasons,
                                                   long startedAt) {
        List<KnowledgeChunk> context = fullContextSource.load(scope);
        if (withinBudget(context, query)) {
            return fullContextResult(query, context, reasons, startedAt);
        }
        return withSelection(hybridResult(query, scope, reasons, startedAt), SelectionReason.FULL_CONTEXT_OVER_BUDGET);
    }

    private RetrievalResult fullContextResult(RetrievalQuery query,
                                               List<KnowledgeChunk> context,
                                               List<DegradationReason> reasons,
                                               long startedAt) {
        List<KnowledgeCitation> citations = context.stream().map(this::toCitation).toList();
        if (citations.isEmpty()) {
            reasons.add(DegradationReason.NO_RESULT);
        }
        return result(query, RetrievalMode.FULL_CONTEXT, citations, reasons, startedAt);
    }

    private boolean withinBudget(List<KnowledgeChunk> context, RetrievalQuery query) {
        long tokens = tokenCounter.countTokens(query.query());
        for (KnowledgeChunk chunk : context) {
            tokens += citationTokens(toCitation(chunk));
            if (tokens > query.contextBudget().availableInputTokens()) {
                return false;
            }
        }
        return true;
    }

    private RetrievalResult keywordResult(RetrievalQuery query,
                                           KnowledgeBaseScope scope,
                                           RetrievalMode selectedMode,
                                           List<DegradationReason> reasons,
                                           long startedAt) {
        try {
            List<RetrievalCandidate> candidates = safeList(
                    keywordRetriever.retrieve(query, scope, query.candidateK()));
            if (candidates.isEmpty()) {
                reasons.add(DegradationReason.NO_RESULT);
            }
            return result(query, selectedMode, toCitations(candidates), reasons, startedAt);
        } catch (RuntimeException exception) {
            reasons.add(DegradationReason.KEYWORD_UNAVAILABLE);
            reasons.add(DegradationReason.NO_RESULT);
            return result(query, selectedMode, List.of(), reasons, startedAt);
        }
    }

    private RetrievalResult vectorResult(RetrievalQuery query,
                                         KnowledgeBaseScope scope,
                                         List<DegradationReason> reasons,
                                         long startedAt) {
        try {
            List<RetrievalCandidate> candidates = safeList(
                    vectorRetriever.retrieve(query, scope, query.candidateK()));
            if (candidates.isEmpty()) {
                reasons.add(DegradationReason.NO_RESULT);
            }
            return result(query, RetrievalMode.VECTOR, toCitations(candidates), reasons, startedAt);
        } catch (RuntimeException exception) {
            reasons.add(DegradationReason.VECTOR_UNAVAILABLE);
            reasons.add(DegradationReason.NO_RESULT);
            return result(query, RetrievalMode.VECTOR, List.of(), reasons, startedAt);
        }
    }

    private RetrievalResult hybridResult(RetrievalQuery query,
                                         KnowledgeBaseScope scope,
                                         List<DegradationReason> reasons,
                                         long startedAt) {
        List<RetrievalCandidate> keywordCandidates = List.of();
        List<RetrievalCandidate> vectorCandidates = List.of();
        boolean keywordAvailable = true;
        boolean vectorAvailable = true;
        try {
            keywordCandidates = safeList(keywordRetriever.retrieve(query, scope, query.candidateK()));
        } catch (RuntimeException exception) {
            keywordAvailable = false;
            reasons.add(DegradationReason.KEYWORD_UNAVAILABLE);
        }
        try {
            vectorCandidates = safeList(vectorRetriever.retrieve(query, scope, query.candidateK()));
        } catch (RuntimeException exception) {
            vectorAvailable = false;
            reasons.add(DegradationReason.VECTOR_UNAVAILABLE);
        }

        if (!keywordAvailable && !vectorAvailable) {
            reasons.add(DegradationReason.NO_RESULT);
            return result(query, RetrievalMode.HYBRID, List.of(), reasons, startedAt);
        }
        if (!keywordAvailable) {
            return degradedSingleSource(query, RetrievalMode.VECTOR, vectorCandidates, reasons, startedAt);
        }
        if (!vectorAvailable) {
            return degradedSingleSource(query, RetrievalMode.KEYWORD, keywordCandidates, reasons, startedAt);
        }

        List<RetrievalCandidate> candidates = RrfRankFusion.fuse(
                keywordCandidates,
                vectorCandidates,
                new RrfRankFusion.Config(
                        rrfConfig.keywordWeight(),
                        rrfConfig.vectorWeight(),
                        rrfConfig.rrfRankConstant(),
                        Math.max(1, keywordCandidates.size() + vectorCandidates.size()),
                        Integer.MAX_VALUE));
        if (candidates.isEmpty()) {
            reasons.add(DegradationReason.NO_RESULT);
        }
        return result(query, RetrievalMode.HYBRID, toCitations(candidates), reasons, startedAt);
    }

    private RetrievalResult degradedSingleSource(RetrievalQuery query,
                                                  RetrievalMode selectedMode,
                                                  List<RetrievalCandidate> candidates,
                                                  List<DegradationReason> reasons,
                                                  long startedAt) {
        if (candidates.isEmpty()) {
            reasons.add(DegradationReason.NO_RESULT);
        }
        return result(query, selectedMode, toCitations(candidates), reasons, startedAt);
    }

    private RetrievalResult result(RetrievalQuery query,
                                   RetrievalMode selectedMode,
                                   List<KnowledgeCitation> citations,
                                   List<DegradationReason> reasons,
                                   long startedAt) {
        var selectionReasons = new ArrayList<SelectionReason>();
        if (selectedMode == RetrievalMode.FULL_CONTEXT) selectionReasons.add(SelectionReason.EXPLICIT_FULL_CONTEXT);
        if (selectedMode == RetrievalMode.EXACT) selectionReasons.add(SelectionReason.EXACT_MATCH);
        if (query.requestedMode() == RetrievalMode.AUTO && selectedMode == RetrievalMode.HYBRID)
            selectionReasons.add(SelectionReason.DEFAULT_HYBRID);
        // 服务等上下文只对候选加分，不改变允许检索的范围。相同分数保持召回顺序。
        List<KnowledgeCitation> ranked = selectedMode == RetrievalMode.FULL_CONTEXT ? citations : citations.stream()
            .sorted(java.util.Comparator.comparingDouble((KnowledgeCitation c) -> relevance(c, query)).reversed()).toList();
        var selection = selectedMode == RetrievalMode.FULL_CONTEXT
            ? new RankedContextSelector.Selection<>(ranked, false)
            : RankedContextSelector.selectWithFacts(ranked,
                query.contextBudget().availableInputTokens() - tokenCounter.countTokens(query.query()),
                query.topK(), rrfConfig.maxChunksPerDocument(), KnowledgeCitation::chunkId,
                KnowledgeCitation::documentId, KnowledgeCitation::content, this::citationTokens);
        List<KnowledgeCitation> selected = selection.items();
        if (selection.budgetTrimmed()) selectionReasons.add(SelectionReason.BUDGET_TRIMMED);
        var failures = new ArrayList<>(reasons.stream().filter(r -> r != DegradationReason.NO_RESULT).distinct().toList());
        if (selected.isEmpty()) {
            selectionReasons.add(SelectionReason.NO_RESULT);
            if (!ranked.isEmpty()) failures.add(DegradationReason.CONTEXT_BUDGET_EXCEEDED);
        }
        return new RetrievalResult(
                query.requestedMode(),
                selectedMode,
                selected,
                !failures.isEmpty(),
                failures,
                (System.nanoTime() - startedAt) / 1_000_000,
                query.traceId(), selectionReasons);
    }

    private long citationTokens(KnowledgeCitation citation) {
        return tokenCounter.countTokens(citation.toString()) + 8;
    }

    private double relevance(KnowledgeCitation citation, RetrievalQuery query) {
        String text = (citation.title() + " " + citation.section() + " " + citation.content()).toLowerCase(java.util.Locale.ROOT);
        long matches = List.of("service", "ruleName", "environment").stream()
            .map(query.queryContext()::get).filter(v -> v != null && !v.isBlank())
            .filter(v -> text.contains(v.toLowerCase(java.util.Locale.ROOT))).count();
        return (citation.finalScore() == null ? 1.0 : citation.finalScore()) * (1 + 0.05 * matches);
    }

    private RetrievalResult withSelection(RetrievalResult result, SelectionReason reason) {
        var selections = new ArrayList<>(result.selectionReasons());
        selections.add(reason);
        return new RetrievalResult(result.requestedMode(), result.selectedMode(), result.citations(), result.degraded(),
            result.degradationReasons(), result.totalElapsedMillis(), result.traceId(), selections);
    }

    private List<RetrievalCandidate> safeList(List<RetrievalCandidate> candidates) {
        return candidates == null ? List.of() : List.copyOf(candidates);
    }

    private List<KnowledgeCitation> toCitations(List<RetrievalCandidate> candidates) {
        return candidates.stream().map(candidate -> new KnowledgeCitation(
                candidate.chunkId(),
                candidate.documentId(),
                candidate.documentVersionId(),
                candidate.title(),
                candidate.section(),
                candidate.source(),
                candidate.content(),
                candidate.keywordRank(),
                candidate.vectorRank(),
                candidate.vectorSimilarity(),
                candidate.keywordScore(),
                candidate.rrfScore(),
                candidate.finalScore(),
                candidate.exactMatch(),
                candidate.exactType())).toList();
    }

    private KnowledgeCitation toCitation(KnowledgeChunk chunk) {
        return new KnowledgeCitation(
                chunk.id(),
                chunk.documentId(),
                chunk.documentVersionId(),
                chunk.title(),
                chunk.section(),
                chunk.source(),
                chunk.content(),
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null);
    }
}
