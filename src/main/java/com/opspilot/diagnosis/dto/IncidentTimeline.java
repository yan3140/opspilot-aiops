package com.opspilot.diagnosis.dto;

import java.time.Instant;
import java.util.List;

/** 按时间排序的事故线索，防止模型凭叙述顺序误判因果关系。 */
public record IncidentTimeline(List<TimelineEntry> entries) {

    public IncidentTimeline {
        entries = List.copyOf(entries);
    }

    public record TimelineEntry(
        Instant observedAt,
        String evidenceId,
        EvidenceBundle.EvidenceSource source,
        String description,
        double relevance
    ) {
        public TimelineEntry(Instant observedAt, String evidenceId, EvidenceBundle.EvidenceSource source,
                             String description) {
            this(observedAt, evidenceId, source, description, 0);
        }
    }
}
