package com.opspilot.demo.controller;

import com.opspilot.demo.service.FaultScenarioService;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("demo")
@RequestMapping("/internal/faults")
public class FaultController {

    private final FaultScenarioService faultScenarioService;

    public FaultController(FaultScenarioService faultScenarioService) {
        this.faultScenarioService = faultScenarioService;
    }

    @PostMapping("/latency")
    public Map<String, Object> latency(@RequestParam boolean enabled) {
        faultScenarioService.setCheckoutLatencyEnabled(enabled);
        return Map.of(
            "scenario", "latency",
            "latencyEnabled", faultScenarioService.isCheckoutLatencyEnabled(),
            "latencyRange", "800-1200ms"
        );
    }
}
