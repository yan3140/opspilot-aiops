package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentEvidenceQualityEvaluatorTest {

    private final AgentEvidenceQualityEvaluator evaluator = new AgentEvidenceQualityEvaluator();

    @Test
    void marks_multiple_successful_sources_as_sufficient() {
        assertThat(evaluator.evaluate(AgentTestFixtures.fullBundle())).isEqualTo(EvidenceQuality.SUFFICIENT);
    }

    @Test
    void marks_single_source_or_tool_failure_as_partial() {
        var partial = new EvidenceBundle(
            AgentTestFixtures.profile(),
            List.of(
                new EvidenceBundle.EvidenceRecord(
                    "alert:A1",
                    EvidenceBundle.EvidenceSource.ALERT,
                    AgentTestFixtures.BASE_TIME,
                    "HighLatency",
                    "service=checkout environment=prod rule=HighLatency",
                    java.util.Map.of()
                ),
                AgentTestFixtures.metric("metric:M1")
            ),
            List.of(ToolResult.failure("log.search", AgentTestFixtures.BASE_TIME, AgentTestFixtures.BASE_TIME, "timeout"))
        );

        assertThat(evaluator.evaluate(partial)).isEqualTo(EvidenceQuality.PARTIAL);
    }
}
