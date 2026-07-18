package com.opspilot.alert.api;

import com.opspilot.alert.domain.IncomingAlert;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record AlertmanagerPayload(
    @NotBlank String service,
    @NotBlank String environment,
    @NotBlank String rule,
    @NotNull Map<String, String> labels
) {

    public IncomingAlert toIncomingAlert() {
        return new IncomingAlert(service, environment, rule, labels);
    }
}
