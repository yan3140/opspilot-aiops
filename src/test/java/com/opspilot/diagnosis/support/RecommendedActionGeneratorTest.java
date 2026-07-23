package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecommendedActionGeneratorTest {

    @Test
    void repairs_actions_that_reference_unknown_evidence() {
        var replies = new ArrayDeque<String>();
        replies.add("""
            {"recommendedActions":[{"title":"检查连接池","description":"人工查看连接池等待队列","riskLevel":"LOW","hypothesisTitle":"Redis 连接池耗尽","evidenceRefs":["missing:X1"]}]}
            """);
        replies.add("""
            {"recommendedActions":[{"title":"检查连接池","description":"人工查看连接池等待队列","riskLevel":"LOW","hypothesisTitle":"Redis 连接池耗尽","evidenceRefs":["metric:M1","log:L1"]}]}
            """);
        AgentDiagnosisClient client = (instructions, input) -> replies.removeFirst();
        var generator = new RecommendedActionGenerator(
            client, new AgentPromptFactory(), new AgentOutputParser(), new AgentOutputValidator()
        );
        var agentInput = new AgentDiagnosisInput(
            AgentTestFixtures.profile(),
            new IncidentTimelineBuilder().build(AgentTestFixtures.fullBundle()),
            List.of()
        );
        var scored = List.of(new ScoredHypothesis(
            new RootCauseHypothesis("Redis 连接池耗尽", "reason", List.of("metric:M1"), List.of(), List.of(), 0.7),
            0.8,
            List.of()
        ));

        var actions = generator.generate(agentInput, scored, AgentTestFixtures.fullBundle().evidenceIds());

        assertThat(actions).hasSize(1);
        assertThat(actions.getFirst().evidenceRefs()).containsExactly("metric:M1", "log:L1");
    }
}
