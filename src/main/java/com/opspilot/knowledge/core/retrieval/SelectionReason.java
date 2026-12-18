package com.opspilot.knowledge.core.retrieval;

/** 正常策略选择不计入运行故障，避免大知识库天然产生高降级率。 */
public enum SelectionReason {
    DEFAULT_HYBRID, EXPLICIT_FULL_CONTEXT, FULL_CONTEXT_OVER_BUDGET,
    EXACT_MATCH, EXACT_MISS_HYBRID, BUDGET_TRIMMED, NO_RESULT
}
