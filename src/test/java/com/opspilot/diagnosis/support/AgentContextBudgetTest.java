package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.*;
import com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource;
import com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry;
import com.opspilot.diagnosis.exception.AgentClientException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AgentContextBudgetTest {
    private final AgentContextBudget budget = new AgentContextBudget(String::length, 2400, 200, 100);
    private final AgentPromptFactory factory = new AgentPromptFactory(budget);

    @Test
    void onsiteEvidenceWinsAndOversizedRankedKnowledgeDoesNotBlockSmallEvidence() {
        var metric = entry("metric:M1", EvidenceSource.PROMETHEUS, "p95 timeout", 0);
        var large = entry("knowledge:large", EvidenceSource.KNOWLEDGE_BASE, "x".repeat(5000), 1);
        var small = entry("knowledge:small", EvidenceSource.KNOWLEDGE_BASE, "check database", 0.5);
        var input = input(List.of(large, metric, small));
        var prompt = factory.prepareHypotheses(input, Set.of("metric:M1", "knowledge:large", "knowledge:small"));
        assertThat(prompt.evidenceIds()).contains("metric:M1", "knowledge:small").doesNotContain("knowledge:large");
        assertThat(prompt.input()).doesNotContain("knowledge:large", "x".repeat(100));
        assertThat(prompt.instructions()).doesNotContain("knowledge:large");
        assertThat(budget.fits(prompt.instructions(), prompt.input())).isTrue();
    }

    @Test
    void duplicateEvidenceIsNotGivenAnotherCitationAndPriorityUsesKnowledgeRank() {
        var entries = List.of(entry("log:first", EvidenceSource.LOKI, "error timeout", 0),
            entry("log:duplicate", EvidenceSource.LOKI, "error timeout", 0),
            entry("knowledge:low", EvidenceSource.KNOWLEDGE_BASE, "low".repeat(160), 0.1),
            entry("knowledge:high", EvidenceSource.KNOWLEDGE_BASE, "high".repeat(120), 0.9));
        var prompt = factory.prepareHypotheses(input(entries), ids(entries));
        assertThat(prompt.evidenceIds()).contains("log:first", "knowledge:high").doesNotContain("log:duplicate");
        assertThat(prompt.input()).doesNotContain("log:duplicate");
    }

    @Test
    void actionsRetainHypothesisReferencesWithTheirActualEvidence() {
        var entries = List.of(entry("log:L1", EvidenceSource.LOKI, "refused", 0),
            entry("knowledge:extra", EvidenceSource.KNOWLEDGE_BASE, "x".repeat(5000), 1));
        var hypothesis = new ScoredHypothesis(new RootCauseHypothesis("connection", "log evidence",
            List.of("log:L1"), List.of(), List.of(), 0.8), 0.8, List.of());
        var prompt = factory.prepareActions(input(entries), List.of(hypothesis), ids(entries));
        assertThat(prompt.evidenceIds()).containsExactly("log:L1");
        assertThat(prompt.input()).contains("refused").doesNotContain("knowledge:extra");
        assertThat(budget.fits(prompt.instructions(), prompt.input())).isTrue();
    }

    @Test
    void oversizedRequiredActionEvidenceAndRepairAreRejected() {
        var entries = List.of(entry("log:L1", EvidenceSource.LOKI, "x".repeat(5000), 0));
        var hypothesis = new ScoredHypothesis(new RootCauseHypothesis("connection", "log evidence",
            List.of("log:L1"), List.of(), List.of(), 0.8), 0.8, List.of());
        assertThatThrownBy(() -> factory.prepareActions(input(entries), List.of(hypothesis), ids(entries)))
            .isInstanceOf(AgentClientException.class).hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");
        assertThatThrownBy(() -> factory.prepareRepair("x".repeat(3000), "invalid JSON", Set.of("log:L1")))
            .isInstanceOf(AgentClientException.class);
    }

    @Test
    void systemInstructionsAndInputShareOneBudget() {
        assertThat(budget.fits("s".repeat(1000), "u".repeat(1000))).isTrue();
        assertThatThrownBy(() -> budget.requireFits("s".repeat(1500), "u".repeat(1000)))
            .isInstanceOf(AgentClientException.class);
        assertThatThrownBy(() -> new com.opspilot.knowledge.core.retrieval.ContextBudget(100, 80, 30))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private AgentDiagnosisInput input(List<TimelineEntry> entries) {
        var timeline = new IncidentTimeline(entries);
        return new AgentDiagnosisInput(AgentTestFixtures.profile(), timeline, new DiagnosticSignalExtractor().extract(timeline));
    }

    private Set<String> ids(List<TimelineEntry> entries) {
        return entries.stream().map(TimelineEntry::evidenceId).collect(java.util.stream.Collectors.toSet());
    }

    private TimelineEntry entry(String id, EvidenceSource source, String content, double rank) {
        return new TimelineEntry(AgentTestFixtures.BASE_TIME, id, source, content, rank);
    }
}
