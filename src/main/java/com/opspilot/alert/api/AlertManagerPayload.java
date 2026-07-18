package com.opspilot.alert.api;

import com.opspilot.alert.domain.IncomingAlert;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record AlertManagerPayload(
    @NotBlank(message = "服务名不能为空") String service,
    @NotBlank(message = "环境不能为空") String environment,
    @NotBlank(message = "告警规则不能为空") String rule,
    @NotNull(message = "告警标签不能为空") Map<String, String> labels
) {

    public IncomingAlert toIncomingAlert() {
        return new IncomingAlert(service, environment, rule, labels);
    }
}
