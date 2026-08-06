package com.opspilot.knowledge.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.knowledge.core.retrieval.ExactMatchType;
import org.junit.jupiter.api.Test;

class OpsPilotExactSignalExtractorTest {

    private final OpsPilotExactSignalExtractor extractor = new OpsPilotExactSignalExtractor();

    @Test
    void shouldClassifyOperationalErrorCodeConfigKeyAndHostPort() {
        var signals = extractor.extract(
            "HIKARI_POOL_TIMEOUT，检查 spring.datasource.url 是否指向 10.0.0.1:5432"
        );

        assertThat(signals).extracting(signal -> signal.type(), signal -> signal.value())
            .contains(
                org.assertj.core.groups.Tuple.tuple(ExactMatchType.ERROR_CODE, "HIKARI_POOL_TIMEOUT"),
                org.assertj.core.groups.Tuple.tuple(ExactMatchType.CONFIG_KEY, "spring.datasource.url"),
                org.assertj.core.groups.Tuple.tuple(ExactMatchType.HOST_OR_PORT, "10.0.0.1:5432")
            );
    }

    @Test
    void shouldNotMistakeNaturalLanguageForAnExactSignal() {
        assertThat(extractor.extract("订单接口延迟升高，想了解排查步骤"))
            .isEmpty();
    }
}
