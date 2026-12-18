package com.opspilot.alert.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 告警 Redis 限流、状态机缓存与独立统计缓冲配置。
 * 待刷库统计前缀与 5 分钟状态 key 彻底分离，避免确认缓存到期顺带清理未刷库增量。
 */
@ConfigurationProperties(prefix = "opspilot.alert.suppression")
public record AlertSuppressionProperties(
    Integer requestsPerSecondLimit,
    Duration pendingLease,
    Duration confirmedTtl,
    String rateKeyPrefix,
    String stateKeyPrefix,
    String statsKeyPrefix
) {

    public static final int DEFAULT_REQUESTS_PER_SECOND_LIMIT = 1_000;
    public static final Duration DEFAULT_PENDING_LEASE = Duration.ofSeconds(15);
    public static final Duration DEFAULT_CONFIRMED_TTL = Duration.ofMinutes(5);
    public static final String DEFAULT_RATE_KEY_PREFIX = "opspilot:alerts:rate:";
    public static final String DEFAULT_STATE_KEY_PREFIX = "opspilot:alerts:v2:state:";
    public static final String DEFAULT_STATS_KEY_PREFIX = "opspilot:alerts:v2:stats:";

    public AlertSuppressionProperties {
        requestsPerSecondLimit = requestsPerSecondLimit == null
            ? DEFAULT_REQUESTS_PER_SECOND_LIMIT
            : requestsPerSecondLimit;
        pendingLease = pendingLease == null ? DEFAULT_PENDING_LEASE : pendingLease;
        confirmedTtl = confirmedTtl == null ? DEFAULT_CONFIRMED_TTL : confirmedTtl;
        rateKeyPrefix = defaultValue(rateKeyPrefix, DEFAULT_RATE_KEY_PREFIX);
        stateKeyPrefix = defaultValue(stateKeyPrefix, DEFAULT_STATE_KEY_PREFIX);
        statsKeyPrefix = defaultValue(statsKeyPrefix, DEFAULT_STATS_KEY_PREFIX);

        if (requestsPerSecondLimit < 1) {
            throw new IllegalArgumentException("requestsPerSecondLimit must be >= 1");
        }
        if (pendingLease.isZero() || pendingLease.isNegative()) {
            throw new IllegalArgumentException("pendingLease must be positive");
        }
        if (confirmedTtl.isZero() || confirmedTtl.isNegative()) {
            throw new IllegalArgumentException("confirmedTtl must be positive");
        }
    }

    public static AlertSuppressionProperties defaults() {
        return new AlertSuppressionProperties(
            DEFAULT_REQUESTS_PER_SECOND_LIMIT,
            DEFAULT_PENDING_LEASE,
            DEFAULT_CONFIRMED_TTL,
            DEFAULT_RATE_KEY_PREFIX,
            DEFAULT_STATE_KEY_PREFIX,
            DEFAULT_STATS_KEY_PREFIX
        );
    }

    public String statsCountsKey() {
        return statsKeyPrefix + "counts";
    }

    public String statsLastSeenKey() {
        return statsKeyPrefix + "last_seen";
    }

    public String statsDirtyKey() {
        return statsKeyPrefix + "dirty";
    }

    private static String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
