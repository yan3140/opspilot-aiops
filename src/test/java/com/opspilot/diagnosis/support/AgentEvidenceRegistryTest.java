package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentEvidenceRegistryTest {

    @Test
    void assigns_stable_source_scoped_evidence_ids() {
        var registry = new AgentEvidenceRegistry();

        var bundle = registry.register(AgentTestFixtures.profile(), List.of(
            ToolResult.success("metric.query", List.of(
                AgentTestFixtures.metric(""),
                AgentTestFixtures.metric("")
            ), AgentTestFixtures.BASE_TIME, AgentTestFixtures.BASE_TIME),
            ToolResult.success("log.search", List.of(AgentTestFixtures.log("")), AgentTestFixtures.BASE_TIME, AgentTestFixtures.BASE_TIME),
            ToolResult.success("knowledge.search", List.of(AgentTestFixtures.knowledge("")), AgentTestFixtures.BASE_TIME, AgentTestFixtures.BASE_TIME)
        ));

        assertThat(bundle.evidence())
            .extracting(EvidenceBundle.EvidenceRecord::evidenceId)
            .containsExactly("alert:A1", "metric:M1", "metric:M2", "log:L1", "knowledge:K1");
    }
}
