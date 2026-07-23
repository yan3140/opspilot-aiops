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
                "%s: %s".formatted(record.sourceReference(), record.content())
            ))
            .toList();
        return new IncidentTimeline(entries);
    }
}
