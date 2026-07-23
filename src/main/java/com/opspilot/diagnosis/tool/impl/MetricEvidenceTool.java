package com.opspilot.diagnosis.tool.impl;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.evidence.service.PrometheusEvidenceClient;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** Prometheus 指标取证工具，只包装 Task 7 客户端，不允许模型传入任意 PromQL。 */
@Component
public class MetricEvidenceTool implements DiagnosisTool {

    public static final String NAME = "metric.query";

    private final PrometheusEvidenceClient prometheusEvidenceClient;

    public MetricEvidenceTool(PrometheusEvidenceClient prometheusEvidenceClient) {
        this.prometheusEvidenceClient = prometheusEvidenceClient;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public ToolResult execute(ToolInput input) {
        Instant startedAt = Instant.now();
        try {
            var query = evidenceQuery(input);
            var evidence = prometheusEvidenceClient.collect(query).stream()
                .map(this::toRecord)
                .toList();
            return ToolResult.success(name(), evidence, startedAt, Instant.now());
        } catch (RuntimeException exception) {
            return ToolResult.failure(name(), startedAt, Instant.now(), exception.getMessage());
        }
    }

    private EvidenceQuery evidenceQuery(ToolInput input) {
        var profile = input.alertProfile();
        return new EvidenceQuery(
            profile.service(),
            profile.environment(),
            profile.labels().get("trace_id"),
            profile.windowStart(),
            profile.windowEnd()
        );
    }

    private EvidenceBundle.EvidenceRecord toRecord(EvidenceItem item) {
        return new EvidenceBundle.EvidenceRecord(
            "",
            EvidenceBundle.EvidenceSource.PROMETHEUS,
            item.observedAt(),
            item.templateId(),
            item.content(),
            item.metadata()
        );
    }
}
