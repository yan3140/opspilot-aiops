package com.opspilot.alert.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record AlertManagerPayload(
    @NotBlank(message = "服务名不能为空") String service,
    @NotBlank(message = "环境不能为空") String environment,
    @NotBlank(message = "告警规则不能为空") String rule,
    @NotEmpty(message = "告警标签不能为空") Map<String, String> labels,
    Map<String, String> commonLabels,
    List<Alert> alerts
) {

    public AlertManagerPayload {
        Map<String, String> mergedLabels = new LinkedHashMap<>();
        putAllNonBlank(mergedLabels, commonLabels);
        if (alerts != null && !alerts.isEmpty()) {
            putAllNonBlank(mergedLabels, alerts.getFirst().labels());
        }
        putAllNonBlank(mergedLabels, labels);

        service = firstNonBlank(service, mergedLabels.get("service"), mergedLabels.get("job"));
        environment = firstNonBlank(environment, mergedLabels.get("environment"), mergedLabels.get("env"));
        rule = firstNonBlank(rule, mergedLabels.get("rule"), mergedLabels.get("alertname"));
        labels = Map.copyOf(mergedLabels);
        commonLabels = commonLabels == null ? Map.of() : Map.copyOf(commonLabels);
        alerts = alerts == null ? List.of() : List.copyOf(alerts);
    }

    public IncomingAlert toIncomingAlert() {
        return new IncomingAlert(service, environment, rule, labels);
    }

    private static void putAllNonBlank(Map<String, String> target, Map<String, String> source) {
        if (source == null) {
            return;
        }
        source.entrySet().stream()
            .filter(entry -> entry.getKey() != null)
            .filter(entry -> entry.getValue() != null && !entry.getValue().isBlank())
            .forEach(entry -> target.put(entry.getKey(), entry.getValue()));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    public record Alert(Map<String, String> labels, Map<String, String> annotations) {

        public Alert {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
        }
    }
}
