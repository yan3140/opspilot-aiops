package com.opspilot.diagnosis.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosisResultEntityTest {

    @Test
    void builds_deduplicated_citation_map_from_hypotheses_and_actions() {
        var hypothesis = new RootCauseHypothesis(
            "Redis 延迟",
            "下游依赖变慢导致请求堆积",
            List.of("metric:M1", "knowledge:K1"),
            List.of("metric:M2"),
            List.of(),
            0.8
        );
        var action = new RecommendedAction(
            "检查 Redis 延迟",
            "人工核对 Redis 延迟和慢命令",
            RecommendedAction.RiskLevel.LOW,
            hypothesis.title(),
            List.of("metric:M1", "log:L1")
        );
        var output = new AgentDiagnosisOutput(
            "Redis 延迟导致请求堆积",
            List.of(new ScoredHypothesis(hypothesis, 0.75, List.of("有日志支撑"))),
            0.75,
            List.of(action),
            List.of(),
            false,
            null
        );

        var result = DiagnosisResultEntity.from(42L, output);

        assertThat(result.citations()).containsExactly(
            Map.of("evidenceId", "metric:M1", "source", "metric"),
            Map.of("evidenceId", "knowledge:K1", "source", "knowledge"),
            Map.of("evidenceId", "metric:M2", "source", "metric"),
            Map.of("evidenceId", "log:L1", "source", "log")
        );
    }
}
