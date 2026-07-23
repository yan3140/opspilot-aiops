package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 根因评分器。
 *
 * <p>模型给出的 initialConfidence 只占一部分权重；指标、日志和知识库证据覆盖会再次校准，
 * 这是让 AI 结论“证据优先”而不是“语言自信”的关键。</p>
 */
@Component
public class HypothesisScorer {

    public List<ScoredHypothesis> score(List<RootCauseHypothesis> hypotheses, EvidenceBundle bundle) {
        Map<String, EvidenceBundle.EvidenceRecord> evidenceById = bundle.evidence().stream()
            .collect(Collectors.toMap(EvidenceBundle.EvidenceRecord::evidenceId, Function.identity()));
        return hypotheses.stream()
            .map(hypothesis -> scoreOne(hypothesis, evidenceById))
            .sorted((left, right) -> Double.compare(right.score(), left.score()))
            .toList();
    }

    private ScoredHypothesis scoreOne(
        RootCauseHypothesis hypothesis,
        Map<String, EvidenceBundle.EvidenceRecord> evidenceById
    ) {
        var notes = new ArrayList<String>();
        double score = hypothesis.initialConfidence() * 0.35;
        if (hasSource(hypothesis, evidenceById, EvidenceBundle.EvidenceSource.PROMETHEUS)) {
            score += 0.25;
            notes.add("有指标证据支撑");
        }
        if (hasSource(hypothesis, evidenceById, EvidenceBundle.EvidenceSource.LOKI)) {
            score += 0.25;
            notes.add("有日志证据支撑");
        }
        if (hasSource(hypothesis, evidenceById, EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE)) {
            score += 0.15;
            notes.add("有知识库引用支撑");
        }
        if (!hypothesis.contradictingEvidenceRefs().isEmpty()) {
            score -= 0.2;
            notes.add("存在反证，降低评分");
        }
        if (!hypothesis.missingEvidence().isEmpty()) {
            score -= 0.1;
            notes.add("存在缺失证据，降低评分");
        }
        return new ScoredHypothesis(hypothesis, score, notes);
    }

    private boolean hasSource(
        RootCauseHypothesis hypothesis,
        Map<String, EvidenceBundle.EvidenceRecord> evidenceById,
        EvidenceBundle.EvidenceSource source
    ) {
        return hypothesis.supportingEvidenceRefs().stream()
            .map(evidenceById::get)
            .anyMatch(record -> record != null && record.source() == source);
    }
}
