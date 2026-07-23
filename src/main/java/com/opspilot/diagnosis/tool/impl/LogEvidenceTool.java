package com.opspilot.diagnosis.tool.impl;

import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.evidence.service.LokiEvidenceClient;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** Loki 日志取证工具，使用受控 LogQL 模板，避免任意日志查询拖垮后端。 */
@Component
public class LogEvidenceTool implements DiagnosisTool {

    public static final String NAME = "log.search";

    private final LokiEvidenceClient lokiEvidenceClient;

    public LogEvidenceTool(LokiEvidenceClient lokiEvidenceClient) {
        this.lokiEvidenceClient = lokiEvidenceClient;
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
            var evidence = lokiEvidenceClient.collect(query).stream()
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
            EvidenceBundle.EvidenceSource.LOKI,
            item.observedAt(),
            item.templateId(),
            item.content(),
            item.metadata()
        );
    }
}
