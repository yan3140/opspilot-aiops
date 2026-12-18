package com.opspilot.alert.service.impl;

import com.opspilot.alert.config.AlertSuppressionProperties;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.service.AlertStatsBufferService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * 基于 Redis Lua 的告警重复统计独立缓冲实现。
 * 使用 counts Hash + last_seen Hash + dirty Set 三键组合，在 O(1) 累加的同时实现 O(batchSize) 原子取数。
 */
@Service
public class AlertStatsBufferServiceImpl implements AlertStatsBufferService {

    private static final DefaultRedisScript<Long> RECORD_STAT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<List> DRAIN_STATS_SCRIPT = new DefaultRedisScript<>();

    static {
        RECORD_STAT_SCRIPT.setLocation(new ClassPathResource("redis/record-alert-stat.lua"));
        RECORD_STAT_SCRIPT.setResultType(Long.class);

        DRAIN_STATS_SCRIPT.setLocation(new ClassPathResource("redis/drain-alert-stats.lua"));
        DRAIN_STATS_SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate redisTemplate;
    private final AlertSuppressionProperties properties;
    private final Clock clock;

    @Autowired
    public AlertStatsBufferServiceImpl(
        StringRedisTemplate redisTemplate,
        AlertSuppressionProperties properties
    ) {
        this(redisTemplate, properties, Clock.systemUTC());
    }

    public AlertStatsBufferServiceImpl(
        StringRedisTemplate redisTemplate,
        AlertSuppressionProperties properties,
        Clock clock
    ) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public void recordDuplicate(Long alertId) {
        Objects.requireNonNull(alertId, "alertId must not be null");
        long nowEpochMillis = Instant.now(clock).toEpochMilli();
        redisTemplate.execute(
            RECORD_STAT_SCRIPT,
            List.of(properties.statsCountsKey(), properties.statsLastSeenKey(), properties.statsDirtyKey()),
            Long.toString(alertId),
            Long.toString(nowEpochMillis)
        );
    }

    @Override
    public List<AlertStatDelta> drainBatch(int batchSize) {
        if (batchSize <= 0) {
            return List.of();
        }
        List<?> raw = redisTemplate.execute(
            DRAIN_STATS_SCRIPT,
            List.of(properties.statsCountsKey(), properties.statsLastSeenKey(), properties.statsDirtyKey()),
            Integer.toString(batchSize)
        );
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() % 3 != 0) {
            throw new IllegalStateException("drain-alert-stats.lua returned malformed tuple list size: " + raw.size());
        }
        List<AlertStatDelta> deltas = new ArrayList<>(raw.size() / 3);
        for (int i = 0; i < raw.size(); i += 3) {
            long alertId = Long.parseLong(raw.get(i).toString());
            long delta = Long.parseLong(raw.get(i + 1).toString());
            long lastSeenMillis = Long.parseLong(raw.get(i + 2).toString());
            deltas.add(new AlertStatDelta(alertId, delta, Instant.ofEpochMilli(lastSeenMillis)));
        }
        return List.copyOf(deltas);
    }

    @Override
    public long pendingCount() {
        Long size = redisTemplate.opsForSet().size(properties.statsDirtyKey());
        return size == null ? 0L : size;
    }
}
