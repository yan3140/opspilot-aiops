package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ToolPlanFactoryTest {

    @Test
    void creates_fixed_metric_log_knowledge_plan() {
        var plan = new ToolPlanFactory().create(AgentTestFixtures.profile());

        assertThat(plan.calls()).extracting("toolName")
            .containsExactly("metric.query", "log.search", "knowledge.search");
    }
}
