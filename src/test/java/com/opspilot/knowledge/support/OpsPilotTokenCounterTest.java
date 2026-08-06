package com.opspilot.knowledge.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OpsPilotTokenCounterTest {

    private final OpsPilotTokenCounter tokenCounter = new OpsPilotTokenCounter();

    @Test
    void shouldEstimateCjkAndLatinTextConservativelyForContextRouting() {
        assertThat(tokenCounter.countTokens("连接池")).isEqualTo(3);
        assertThat(tokenCounter.countTokens("abcdefgh")).isEqualTo(2);
        assertThat(tokenCounter.countTokens("连接池 abcdefgh")).isEqualTo(5);
    }

    @Test
    void shouldTreatBlankInputAsZeroTokens() {
        assertThat(tokenCounter.countTokens(" \t\n")).isZero();
        assertThat(tokenCounter.countTokens(null)).isZero();
    }
}
