package com.opspilot.diagnosis.dto;

import java.util.List;

/** 经过程序归一化后的根因评分，最终报告只使用这个结果而不是裸模型置信度。 */
public record ScoredHypothesis(
    RootCauseHypothesis hypothesis,
    double score,
    List<String> scoringNotes
) {

    public ScoredHypothesis {
        score = Math.max(0, Math.min(1, score));
        scoringNotes = List.copyOf(scoringNotes);
    }
}
