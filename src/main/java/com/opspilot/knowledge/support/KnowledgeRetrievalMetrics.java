package com.opspilot.knowledge.support;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 为三类检索候选源分别计时。不能只观察融合后的总耗时，否则无法判断是关键词 SQL 还是向量库拖慢了诊断。
 */
@Component
public class KnowledgeRetrievalMetrics {

    private static final String METRIC_NAME = "opspilot.knowledge.retrieval.duration";

    private final MeterRegistry meterRegistry;

    public KnowledgeRetrievalMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public <T> T record(String source, Supplier<T> operation) {
        return Timer.builder(METRIC_NAME)
            .description("OpsPilot knowledge retrieval candidate-source duration")
            .tag("source", source)
            .register(meterRegistry)
            .record(operation);
    }
}
