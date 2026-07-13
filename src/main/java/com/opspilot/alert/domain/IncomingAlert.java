package com.opspilot.alert.domain;

import java.util.Map;

public record IncomingAlert(
    String service,
    String environment,
    String rule,
    Map<String, String> labels
) {

    public IncomingAlert {
        labels = Map.copyOf(labels);
    }

    public static IncomingAlert sample(
        String service,
        String environment,
        String rule,
        Map<String, String> labels
    ) {
        return new IncomingAlert(service, environment, rule, labels);
    }
}
