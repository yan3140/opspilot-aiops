package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.exception.AgentOutputValidationException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentOutputValidatorTest {

    private final AgentOutputValidator validator = new AgentOutputValidator();

    @Test
    void rejects_unknown_evidence_refs_and_unsafe_actions() {
        assertThatThrownBy(() -> validator.validateHypotheses(List.of(new RootCauseHypothesis(
            "猜测根因", "无证据", List.of("fake:E1"), List.of(), List.of(), 0.5
        )), AgentTestFixtures.fullBundle().evidenceIds()))
            .isInstanceOf(AgentOutputValidationException.class)
            .hasMessageContaining("不存在");

        assertThatThrownBy(() -> validator.validateActions(List.of(new RecommendedAction(
            "自动重启", "自动重启 checkout 服务", RecommendedAction.RiskLevel.HIGH, "x", List.of("metric:M1")
        )), AgentTestFixtures.fullBundle().evidenceIds()))
            .isInstanceOf(AgentOutputValidationException.class)
            .hasMessageContaining("越权");
    }
}
