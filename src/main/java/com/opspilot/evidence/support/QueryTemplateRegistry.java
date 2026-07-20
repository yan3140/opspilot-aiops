package com.opspilot.evidence.support;

import com.opspilot.evidence.dto.EvidenceQuery;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * PromQL/LogQL 白名单。
 * 查询语句只在此处定义，外部输入只能替换经过转义的标签值，防止任意查询注入。
 */
@Component
public class QueryTemplateRegistry {

    private static final Map<String, String> PROMETHEUS_TEMPLATES = prometheusTemplates();
    private static final Map<String, String> LOKI_TEMPLATES = lokiTemplates();

    public List<String> prometheusTemplateIds() {
        return List.copyOf(PROMETHEUS_TEMPLATES.keySet());
    }

    public Map<String, String> renderPrometheusQueries(EvidenceQuery query) {
        return render(PROMETHEUS_TEMPLATES, query);
    }

    public List<String> lokiTemplateIds() {
        return List.copyOf(LOKI_TEMPLATES.keySet());
    }

    public Map<String, String> renderLokiQueries(EvidenceQuery query) {
        if (query.traceId() == null || query.traceId().isBlank()) {
            return render(
                Map.of("service-error-logs", LOKI_TEMPLATES.get("service-error-logs")),
                query
            );
        }
        return render(LOKI_TEMPLATES, query);
    }

    private Map<String, String> render(Map<String, String> templates, EvidenceQuery query) {
        var rendered = new LinkedHashMap<String, String>();
        templates.forEach((id, template) -> rendered.put(
            id,
            template
                .replace("${service}", escapeLabelValue(query.service()))
                .replace("${environment}", escapeLabelValue(query.environment()))
                .replace("${traceId}", escapeLabelValue(query.traceId()))
        ));
        return Collections.unmodifiableMap(rendered);
    }

    private String escapeLabelValue(String value) {
        if (value == null) {
            return "";
        }
        return value
            .replace("\\", "\\\\")
            .replace("\n", "\\n")
            .replace("\"", "\\\"");
    }

    private static Map<String, String> prometheusTemplates() {
        var templates = new LinkedHashMap<String, String>();
        templates.put(
            "http-latency-p95",
            "histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket"
                + "{service=\"${service}\",environment=\"${environment}\"}[5m])))"
        );
        templates.put(
            "http-error-rate",
            "sum(rate(http_server_requests_seconds_count{service=\"${service}\","
                + "environment=\"${environment}\",status=~\"5..\"}[5m])) / "
                + "clamp_min(sum(rate(http_server_requests_seconds_count{service=\"${service}\","
                + "environment=\"${environment}\"}[5m])), 0.001)"
        );
        templates.put(
            "jvm-heap",
            "sum(jvm_memory_used_bytes{service=\"${service}\",environment=\"${environment}\",area=\"heap\"})"
        );
        templates.put(
            "db-pool-pending",
            "sum(hikaricp_connections_pending{service=\"${service}\",environment=\"${environment}\"})"
        );
        return Collections.unmodifiableMap(templates);
    }

    private static Map<String, String> lokiTemplates() {
        var templates = new LinkedHashMap<String, String>();
        templates.put(
            "service-error-logs",
            "{service=\"${service}\",environment=\"${environment}\"} |~ \"(?i)error|exception\""
        );
        templates.put(
            "trace-logs",
            "{service=\"${service}\",environment=\"${environment}\"} |= \"${traceId}\""
        );
        return Collections.unmodifiableMap(templates);
    }
}
