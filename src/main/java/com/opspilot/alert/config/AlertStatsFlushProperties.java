package com.opspilot.alert.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 重复告警异步统计刷库配置。
 * 默认每 15 秒以小批次将 Redis 聚合增量合并回 PostgreSQL，与 Webhook 请求链路解耦。
 */
@ConfigurationProperties(prefix = "opspilot.alert.stats-flush")
public record AlertStatsFlushProperties(
    Boolean enabled,
    Duration interval,
    Integer batchSize,
    Integer maxBatchesPerRun
) {

    public static final boolean DEFAULT_ENABLED = true;
    public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(15);
    public static final int DEFAULT_BATCH_SIZE = 100;
    public static final int DEFAULT_MAX_BATCHES_PER_RUN = 10;

    public AlertStatsFlushProperties {
        enabled = enabled == null ? DEFAULT_ENABLED : enabled;
        interval = interval == null ? DEFAULT_INTERVAL : interval;
        batchSize = batchSize == null ? DEFAULT_BATCH_SIZE : batchSize;
        maxBatchesPerRun = maxBatchesPerRun == null ? DEFAULT_MAX_BATCHES_PER_RUN : maxBatchesPerRun;

        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("interval must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        if (maxBatchesPerRun < 1) {
            throw new IllegalArgumentException("maxBatchesPerRun must be >= 1");
        }
    }

    public static AlertStatsFlushProperties defaults() {
        return new AlertStatsFlushProperties(
            DEFAULT_ENABLED,
            DEFAULT_INTERVAL,
            DEFAULT_BATCH_SIZE,
            DEFAULT_MAX_BATCHES_PER_RUN
        );
    }
}
