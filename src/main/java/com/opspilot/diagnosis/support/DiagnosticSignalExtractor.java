package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.DiagnosticSignal;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.dto.IncidentTimeline;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** 从时间线中提取可解释的异常信号，模型只基于这些信号展开候选根因。 */
@Component
public class DiagnosticSignalExtractor {

    public List<DiagnosticSignal> extract(IncidentTimeline timeline) {
        var signals = new ArrayList<DiagnosticSignal>();
        for (IncidentTimeline.TimelineEntry entry : timeline.entries()) {
            String text = entry.description().toLowerCase(Locale.ROOT);
            if (entry.source() == EvidenceBundle.EvidenceSource.PROMETHEUS
                && containsAny(text, "latency", "p95", "error", "pending", "timeout", "0.9")) {
                signals.add(signal("指标异常", "指标证据显示延迟、错误率或资源等待异常。", entry.evidenceId(), 0.75));
            }
            if (entry.source() == EvidenceBundle.EvidenceSource.LOKI
                && containsAny(text, "exception", "error", "timeout", "refused", "失败")) {
                signals.add(signal("日志异常", "日志证据出现异常、超时或连接失败关键字。", entry.evidenceId(), 0.8));
            }
            if (entry.source() == EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE) {
                signals.add(new DiagnosticSignal(
                    "知识库匹配",
                    DiagnosticSignal.SignalType.SUPPORTING,
                    0.55,
                    "知识库提供了相关排查手册或历史经验。",
                    List.of(entry.evidenceId())
                ));
            }
            if (entry.source() == EvidenceBundle.EvidenceSource.TOOL_ERROR) {
                signals.add(new DiagnosticSignal(
                    "证据缺失",
                    DiagnosticSignal.SignalType.MISSING,
                    1,
                    "取证工具失败，需要在报告中标记缺失证据。",
                    List.of(entry.evidenceId())
                ));
            }
        }
        return signals;
    }

    private DiagnosticSignal signal(String name, String description, String evidenceId, double strength) {
        return new DiagnosticSignal(name, DiagnosticSignal.SignalType.SUPPORTING, strength, description, List.of(evidenceId));
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
