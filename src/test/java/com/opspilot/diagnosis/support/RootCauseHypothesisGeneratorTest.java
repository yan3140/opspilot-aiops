package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

class RootCauseHypothesisGeneratorTest {

    @Test
    void removedEvidenceCannotBeReintroducedByModelOrRepair() {
        var entries = java.util.List.of(
            new com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry(AgentTestFixtures.BASE_TIME,
                "log:L1", com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.LOKI, "error timeout"),
            new com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry(AgentTestFixtures.BASE_TIME,
                "knowledge:removed", com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE, "异常".repeat(10000)));
        var requests = new java.util.ArrayList<String>();
        AgentDiagnosisClient client = (instructions, input) -> {
            requests.add(instructions);
            return "{\"hypotheses\":[{\"title\":\"timeout\",\"reasoning\":\"log\",\"supportingEvidenceRefs\":[\"knowledge:removed\"],\"contradictingEvidenceRefs\":[],\"missingEvidence\":[],\"initialConfidence\":0.7}]}";
        };
        var generator = new RootCauseHypothesisGenerator(client, new AgentPromptFactory(), new AgentOutputParser(), new AgentOutputValidator());
        var input = new AgentDiagnosisInput(AgentTestFixtures.profile(),
            new com.opspilot.diagnosis.dto.IncidentTimeline(entries), java.util.List.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> generator.generate(input, java.util.Set.of("log:L1", "knowledge:removed")))
            .isInstanceOf(com.opspilot.diagnosis.exception.AgentOutputValidationException.class);
        assertThat(requests).hasSize(2).allSatisfy(text -> assertThat(text).doesNotContain("knowledge:removed"));
    }

    @Test
    void mustNotCallModelWhenEvenOneNecessaryEvidenceCannotFit() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        AgentDiagnosisClient client = (instructions, input) -> {
            calls.incrementAndGet();
            return "{\"hypotheses\":[{\"title\":\"timeout\",\"reasoning\":\"log\",\"supportingEvidenceRefs\":[\"log:L1\"],\"contradictingEvidenceRefs\":[],\"missingEvidence\":[],\"initialConfidence\":0.7}]}";
        };
        var generator = new RootCauseHypothesisGenerator(client, new AgentPromptFactory(),
            new AgentOutputParser(), new AgentOutputValidator());
        var timeline = new com.opspilot.diagnosis.dto.IncidentTimeline(java.util.List.of(
            new com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry(AgentTestFixtures.BASE_TIME,
                "log:L1", com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.LOKI, "异常".repeat(10000))));
        var input = new AgentDiagnosisInput(AgentTestFixtures.profile(), timeline, java.util.List.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> generator.generate(input, java.util.Set.of("log:L1")))
            .isInstanceOf(com.opspilot.diagnosis.exception.AgentClientException.class)
            .hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");
        assertThat(calls.get()).isZero();
    }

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
