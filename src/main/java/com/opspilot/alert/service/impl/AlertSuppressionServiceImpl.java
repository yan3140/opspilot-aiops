package com.opspilot.alert.service.impl;

import com.opspilot.alert.config.AlertSuppressionProperties;
import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis Lua 告警限流与两阶段状态机实现。
 * 三个单职责 Lua 脚本分别处理入口占位/命中（accept）、提交后回填（confirm）和失败释放（rollback），
 * 使用独立 Hash key 前缀平滑隔离旧版 String 计数 key，并在 CONFIRMED 命中时尽力累加独立待刷库统计。
 */
@Service
public class AlertSuppressionServiceImpl implements AlertSuppressionService {

    private static final DefaultRedisScript<List> ACCEPT_ALERT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> CONFIRM_ALERT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> ROLLBACK_ALERT_SCRIPT = new DefaultRedisScript<>();

    static {
        ACCEPT_ALERT_SCRIPT.setLocation(new ClassPathResource("redis/accept-alert.lua"));
        ACCEPT_ALERT_SCRIPT.setResultType(List.class);

        CONFIRM_ALERT_SCRIPT.setLocation(new ClassPathResource("redis/confirm-alert.lua"));
        CONFIRM_ALERT_SCRIPT.setResultType(Long.class);

        ROLLBACK_ALERT_SCRIPT.setLocation(new ClassPathResource("redis/rollback-alert.lua"));
        ROLLBACK_ALERT_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redisTemplate;
    private final AlertSuppressionProperties properties;
    private final Clock clock;
    private final Supplier<String> tokenGenerator;

    @Autowired
    public AlertSuppressionServiceImpl(
        StringRedisTemplate redisTemplate,
        AlertSuppressionProperties properties
    ) {
        this(redisTemplate, properties, Clock.systemUTC(), () -> UUID.randomUUID().toString());
    }

    public AlertSuppressionServiceImpl(
        StringRedisTemplate redisTemplate,
        AlertSuppressionProperties properties,
        Clock clock,
        Supplier<String> tokenGenerator
    ) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.tokenGenerator = Objects.requireNonNull(tokenGenerator, "tokenGenerator must not be null");
    }

    /** 使用 UTC 秒窗口限流；测试可注入 Clock 固定时间，注入 tokenGenerator 固定租约 token。 */
    @Override
    public AlertSuppressionResult suppress(AlertFingerprint fingerprint) {
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Instant now = Instant.now(clock);
        long epochSecond = now.getEpochSecond();
        long epochMillis = now.toEpochMilli();
        String leaseToken = tokenGenerator.get();
        List<?> result = redisTemplate.execute(
            ACCEPT_ALERT_SCRIPT,
            List.of(
                rateKey(epochSecond),
                stateKey(fingerprint),
                properties.statsCountsKey(),
                properties.statsLastSeenKey(),
                properties.statsDirtyKey()
            ),
            Integer.toString(properties.requestsPerSecondLimit()),
            Long.toString(properties.pendingLease().toMillis()),
            leaseToken,
            Long.toString(epochMillis)
        );
        if (result == null || result.size() < 6) {
            throw new IllegalStateException("accept-alert.lua returned unexpected result: " + result);
        }
        AlertDecision decision = AlertDecision.valueOf(result.get(0).toString());
        long count = Long.parseLong(result.get(1).toString());
        long ttlMillis = Long.parseLong(result.get(2).toString());
        String returnedToken = result.get(3).toString();
        String returnedAlertId = result.get(4).toString();
        boolean statsRecorded = "1".equals(result.get(5).toString());

        return switch (decision) {
            case ACCEPTED -> AlertSuppressionResult.accepted(count, ttlMillis, returnedToken);
            case PENDING -> AlertSuppressionResult.pending(count, ttlMillis);
            case DUPLICATE -> AlertSuppressionResult.confirmedDuplicate(
                count,
                ttlMillis,
                Long.parseLong(returnedAlertId),
                statsRecorded
            );
            case RATE_LIMITED -> AlertSuppressionResult.rateLimited(count, ttlMillis);
        };
    }

    @Override
    public boolean confirm(AlertFingerprint fingerprint, String leaseToken, Long alertId) {
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(leaseToken, "leaseToken must not be null");
        Objects.requireNonNull(alertId, "alertId must not be null");
        Long updated = redisTemplate.execute(
            CONFIRM_ALERT_SCRIPT,
            List.of(stateKey(fingerprint)),
            leaseToken,
            Long.toString(alertId),
            Long.toString(properties.confirmedTtl().toMillis())
        );
        return Long.valueOf(1L).equals(updated);
    }

    @Override
    public boolean rollback(AlertFingerprint fingerprint, String leaseToken) {
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(leaseToken, "leaseToken must not be null");
        Long deleted = redisTemplate.execute(
            ROLLBACK_ALERT_SCRIPT,
            List.of(stateKey(fingerprint)),
            leaseToken
        );
        return Long.valueOf(1L).equals(deleted);
    }

    /** 返回当前配置下的指纹状态 Hash key，供测试精确清理而不硬编码前缀。 */
    public String stateKey(AlertFingerprint fingerprint) {
        return properties.stateKeyPrefix() + fingerprint.value();
    }

    private String rateKey(long epochSecond) {
        return properties.rateKeyPrefix() + epochSecond;
    }
}
