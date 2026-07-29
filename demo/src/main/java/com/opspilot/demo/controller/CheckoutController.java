package com.opspilot.demo.controller;

import com.opspilot.demo.service.FaultScenarioService;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CheckoutController {

    private final FaultScenarioService faultScenarioService;

    public CheckoutController(FaultScenarioService faultScenarioService) {
        this.faultScenarioService = faultScenarioService;
    }

    @GetMapping("/checkout")
    public Map<String, Object> checkout() {
        faultScenarioService.applyCheckoutLatencyIfEnabled();
        return Map.of(
            "service", "checkout",
            "status", "OK",
            "timestamp", Instant.now().toString()
        );
    }
}
