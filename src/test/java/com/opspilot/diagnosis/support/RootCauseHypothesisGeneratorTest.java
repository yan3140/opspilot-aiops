package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

class RootCauseHypothesisGeneratorTest {

    @Test
    void repairs_invalid_json_once_before_returning_hypotheses() {
        var replies = new ArrayDeque<String>();
        replies.add("不是 JSON");
        replies.add("""
            {"hypotheses":[{"title":"Redis 连接池耗尽","reasoning":"日志和指标共同指向超时","supportingEvidenceRefs":["metric:M1","log:L1"],"contradictingEvidenceRefs":[],"missingEvidence":[],"initialConfidence":0.7}]}
            """);
        AgentDiagnosisClient client = (instructions, input) -> replies.removeFirst();
        var generator = new RootCauseHypothesisGenerator(
            client, new AgentPromptFactory(), new AgentOutputParser(), new AgentOutputValidator()
        );
        var agentInput = new AgentDiagnosisInput(
            AgentTestFixtures.profile(),
            new IncidentTimelineBuilder().build(AgentTestFixtures.fullBundle()),
            new DiagnosticSignalExtractor().extract(new IncidentTimelineBuilder().build(AgentTestFixtures.fullBundle()))
        );

        var hypotheses = generator.generate(agentInput, AgentTestFixtures.fullBundle().evidenceIds());

        assertThat(hypotheses).hasSize(1);
        assertThat(hypotheses.getFirst().title()).contains("Redis");
    }
}
