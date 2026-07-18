package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/** Redis Lua 告警抑制实现；脚本保证限流计数与去重计数在同一 Redis 原子单元内完成。 */
@Service
public class AlertSuppressionServiceImpl implements AlertSuppressionService {

    private static final DefaultRedisScript<List> ACCEPT_ALERT_SCRIPT = new DefaultRedisScript<>();

    static {
        ACCEPT_ALERT_SCRIPT.setLocation(new ClassPathResource("redis/accept-alert.lua"));
        ACCEPT_ALERT_SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate redisTemplate;
    private final int requestsPerSecondLimit;
    private final Duration duplicateWindow;
    private final Clock clock;

    @Autowired
    public AlertSuppressionServiceImpl(StringRedisTemplate redisTemplate) {
        this(redisTemplate, 1_000, Duration.ofMinutes(5), Clock.systemUTC());
    }

    public AlertSuppressionServiceImpl(
        StringRedisTemplate redisTemplate,
        int requestsPerSecondLimit,
        Duration duplicateWindow,
        Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.requestsPerSecondLimit = requestsPerSecondLimit;
        this.duplicateWindow = duplicateWindow;
        this.clock = clock;
    }

    /** 使用 UTC 秒作为全局限流窗口；测试可注入 Clock 固定窗口边界。 */
    @Override
    public AlertSuppressionResult suppress(AlertFingerprint fingerprint) {
        long epochSecond = Instant.now(clock).getEpochSecond();
        List<?> result = redisTemplate.execute(
            ACCEPT_ALERT_SCRIPT,
            List.of("opspilot:alerts:rate:" + epochSecond, "opspilot:alerts:fingerprint:" + fingerprint.value()),
            Integer.toString(requestsPerSecondLimit),
            Long.toString(duplicateWindow.toSeconds())
        );
        return new AlertSuppressionResult(
            AlertDecision.valueOf(result.get(0).toString()),
            Long.parseLong(result.get(1).toString()),
            Long.parseLong(result.get(2).toString())
        );
    }
}
