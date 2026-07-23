package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import java.util.List;
import org.junit.jupiter.api.Test;

class HypothesisScorerTest {

    @Test
    void combines_model_confidence_with_metric_log_and_knowledge_support() {
        var hypothesis = new RootCauseHypothesis(
            "Redis 连接池耗尽",
            "三类证据一致",
            List.of("metric:M1", "log:L1", "knowledge:K1"),
            List.of(),
            List.of(),
            0.5
        );

        var scored = new HypothesisScorer().score(List.of(hypothesis), AgentTestFixtures.fullBundle());

        assertThat(scored.getFirst().score()).isCloseTo(0.825, org.assertj.core.data.Offset.offset(0.000001));
        assertThat(scored.getFirst().scoringNotes()).contains("有指标证据支撑", "有日志证据支撑", "有知识库引用支撑");
    }
}
