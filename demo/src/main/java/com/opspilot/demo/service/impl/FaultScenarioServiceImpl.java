package com.opspilot.demo.service.impl;

import com.opspilot.demo.service.FaultScenarioService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Service;

@Service
public class FaultScenarioServiceImpl implements FaultScenarioService {

    private static final int MIN_LATENCY_MILLIS = 800;
    private static final int MAX_LATENCY_MILLIS = 1_200;

    private final AtomicBoolean checkoutLatencyEnabled = new AtomicBoolean(false);

    @Override
    public void setCheckoutLatencyEnabled(boolean enabled) {
        checkoutLatencyEnabled.set(enabled);
    }

    @Override
    public boolean isCheckoutLatencyEnabled() {
        return checkoutLatencyEnabled.get();
    }

    @Override
    public void applyCheckoutLatencyIfEnabled() {
        if (!checkoutLatencyEnabled.get()) {
            return;
        }
        int delayMillis = ThreadLocalRandom.current().nextInt(MIN_LATENCY_MILLIS, MAX_LATENCY_MILLIS + 1);
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Demo latency fault was interrupted", exception);
        }
    }
}
