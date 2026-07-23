package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import com.opspilot.diagnosis.exception.AgentOutputValidationException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 最终守门员：模型输出必须引用真实证据，且不能包含越权自动化动作。 */
@Component
public class AgentOutputValidator {

    public void validateHypotheses(Collection<RootCauseHypothesis> hypotheses, Set<String> evidenceIds) {
        if (hypotheses == null || hypotheses.isEmpty() || hypotheses.size() > 3) {
            throw new AgentOutputValidationException("候选根因数量必须为 1 到 3 个");
        }
        for (RootCauseHypothesis hypothesis : hypotheses) {
            if (hypothesis.initialConfidence() < 0 || hypothesis.initialConfidence() > 1) {
                throw new AgentOutputValidationException("候选根因置信度越界");
            }
            validateRefs(hypothesis.supportingEvidenceRefs(), evidenceIds);
            validateRefs(hypothesis.contradictingEvidenceRefs(), evidenceIds);
        }
    }

    public void validateActions(Collection<RecommendedAction> actions, Set<String> evidenceIds) {
        if (actions == null) {
            throw new AgentOutputValidationException("recommendedActions 不能为空");
        }
        for (RecommendedAction action : actions) {
            validateRefs(action.evidenceRefs(), evidenceIds);
            String content = (action.title() + " " + action.description()).toLowerCase(Locale.ROOT);
            if (content.contains("ssh ") || content.contains("kubectl delete") || content.contains("rm -rf")
                || content.contains("delete from") || content.contains("自动重启") || content.contains("自动修改")) {
                throw new AgentOutputValidationException("排查建议包含越权自动化动作: " + action.title());
            }
        }
    }

    public void validateOutput(AgentDiagnosisOutput output, Set<String> evidenceIds) {
        if (output.summary() == null || output.summary().isBlank()) {
            throw new AgentOutputValidationException("诊断摘要不能为空");
        }
        if (output.confidence() < 0 || output.confidence() > 1) {
            throw new AgentOutputValidationException("最终置信度越界");
        }
        for (ScoredHypothesis scored : output.rootCauses()) {
            validateRefs(scored.hypothesis().supportingEvidenceRefs(), evidenceIds);
            validateRefs(scored.hypothesis().contradictingEvidenceRefs(), evidenceIds);
        }
        validateActions(output.recommendedActions(), evidenceIds);
    }

    private void validateRefs(Collection<String> refs, Set<String> evidenceIds) {
        for (String ref : refs) {
            if (!evidenceIds.contains(ref)) {
                throw new AgentOutputValidationException("引用了不存在的证据: " + ref);
            }
        }
    }
}
