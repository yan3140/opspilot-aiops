package com.opspilot.demo.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class FaultScenarioTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void checkout_is_fast_until_latency_fault_is_enabled() throws Exception {
        mvc.perform(post("/internal/faults/latency").param("enabled", "false"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.latencyEnabled").value(false));

        List<Long> normalDurations = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            normalDurations.add(measureCheckoutMillis());
        }

        assertThat(p95(normalDurations)).isLessThan(100L);

        mvc.perform(post("/internal/faults/latency").param("enabled", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.latencyEnabled").value(true));

        long delayedMillis = measureCheckoutMillis();

        assertThat(delayedMillis).isBetween(750L, 1_350L);

        mvc.perform(post("/internal/faults/latency").param("enabled", "false"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.latencyEnabled").value(false));

        assertThat(measureCheckoutMillis()).isLessThan(100L);
    }

    @Test
    void fault_endpoint_is_available_only_with_demo_profile() throws Exception {
        mvc.perform(get("/actuator/health"))
            .andExpect(status().isOk());

        mvc.perform(post("/internal/faults/latency").param("enabled", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scenario").value("latency"))
            .andExpect(jsonPath("$.latencyRange").value("800-1200ms"));
    }

    private long measureCheckoutMillis() throws Exception {
        long start = System.nanoTime();
        mvc.perform(get("/checkout"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.service").value("checkout"))
            .andExpect(jsonPath("$.status").value("OK"));
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    private static long p95(List<Long> values) {
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = (int) Math.ceil(sorted.size() * 0.95) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }
}
