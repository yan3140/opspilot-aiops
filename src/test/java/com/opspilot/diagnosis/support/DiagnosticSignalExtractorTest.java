package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DiagnosticSignalExtractorTest {

    @Test
    void extracts_supported_signals_from_metric_log_and_knowledge_entries() {
        var timeline = new IncidentTimelineBuilder().build(AgentTestFixtures.fullBundle());

        var signals = new DiagnosticSignalExtractor().extract(timeline);

        assertThat(signals).extracting("name")
            .contains("指标异常", "日志异常", "知识库匹配");
        assertThat(signals).allSatisfy(signal -> assertThat(signal.evidenceRefs()).isNotEmpty());
    }
}
