package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.dto.IncidentTimeline;
import java.util.Comparator;
import org.springframework.stereotype.Component;

/** 按 observedAt 排序证据，保证后续根因分析基于真实时间顺序。 */
@Component
public class IncidentTimelineBuilder {

    public IncidentTimeline build(EvidenceBundle bundle) {
        var entries = bundle.evidence().stream()
            .sorted(Comparator.comparing(EvidenceBundle.EvidenceRecord::observedAt))
            .map(record -> new IncidentTimeline.TimelineEntry(
                record.observedAt(),
                record.evidenceId(),
                record.source(),
                "%s: %s".formatted(record.sourceReference(), record.content()),
                relevance(record)
            ))
            .toList();
        return new IncidentTimeline(entries);
    }

    private double relevance(EvidenceBundle.EvidenceRecord record) {
        String score = record.metadata().getOrDefault("multiQueryRrfScore", "0");
        try {
            double value = Double.parseDouble(score);
            return Double.isFinite(value) ? value : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
