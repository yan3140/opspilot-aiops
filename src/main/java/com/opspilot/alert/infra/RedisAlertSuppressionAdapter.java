package com.opspilot.alert.infra;

import com.opspilot.alert.application.AlertDecision;
import com.opspilot.alert.application.AlertSuppressionPort;
import com.opspilot.alert.application.AlertSuppressionResult;
import com.opspilot.alert.domain.AlertFingerprint;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class RedisAlertSuppressionAdapter implements AlertSuppressionPort {

    private static final DefaultRedisScript<List> ACCEPT_ALERT_SCRIPT = new DefaultRedisScript<>();

    static {
        ACCEPT_ALERT_SCRIPT.setLocation(new ClassPathResource("redis/accept-alert.lua"));
        ACCEPT_ALERT_SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate redisTemplate;
    private final int requestsPerSecondLimit;
    private final Duration duplicateWindow;

    @Autowired
    public RedisAlertSuppressionAdapter(StringRedisTemplate redisTemplate) {
        this(redisTemplate, 1_000, Duration.ofMinutes(5));
    }

    public RedisAlertSuppressionAdapter(
        StringRedisTemplate redisTemplate,
        int requestsPerSecondLimit,
        Duration duplicateWindow
    ) {
        this.redisTemplate = redisTemplate;
        this.requestsPerSecondLimit = requestsPerSecondLimit;
        this.duplicateWindow = duplicateWindow;
    }

    @Override
    public AlertSuppressionResult suppress(AlertFingerprint fingerprint) {
        long epochSecond = Instant.now().getEpochSecond();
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
