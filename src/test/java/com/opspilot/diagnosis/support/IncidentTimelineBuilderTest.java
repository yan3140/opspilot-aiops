package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class IncidentTimelineBuilderTest {

    @Test
    void orders_evidence_by_observed_time() {
        var timeline = new IncidentTimelineBuilder().build(AgentTestFixtures.fullBundle());

        assertThat(timeline.entries()).extracting("evidenceId")
            .containsExactly("metric:M1", "log:L1", "knowledge:K1", "alert:A1");
    }
}
