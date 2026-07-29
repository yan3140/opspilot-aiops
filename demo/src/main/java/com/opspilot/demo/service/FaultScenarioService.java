package com.opspilot.demo.service;

public interface FaultScenarioService {

    void setCheckoutLatencyEnabled(boolean enabled);

    boolean isCheckoutLatencyEnabled();

    void applyCheckoutLatencyIfEnabled();
}
