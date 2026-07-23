package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AgentPromptFactoryTest {

    @Test
    void prompts_constrain_json_and_registered_evidence_ids() {
        var factory = new AgentPromptFactory();

        String prompt = factory.hypothesisInstructions(Set.of("metric:M1", "log:L1"));

        assertThat(prompt).contains("纯 JSON");
        assertThat(prompt).contains("metric:M1");
        assertThat(prompt).contains("hypotheses");
    }
}
