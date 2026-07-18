package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AlertSuppressionServiceImplTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private AlertSuppressionServiceImpl alertSuppressionService;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        StringRedisTemplate redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        alertSuppressionService = new AlertSuppressionServiceImpl(
            redisTemplate,
            2,
            Duration.ofMinutes(5),
            Clock.fixed(Instant.parse("2026-07-18T15:00:00Z"), ZoneOffset.UTC)
        );
    }

    @AfterEach
    void tearDown() {
        connectionFactory.getConnection().serverCommands().flushAll();
        connectionFactory.destroy();
    }

    @Test
    void accepts_the_first_fingerprint_and_marks_a_window_duplicate_with_an_incremented_count() {
        AlertFingerprint fingerprint = fingerprintFor("checkout", "HighLatency");

        assertThat(alertSuppressionService.suppress(fingerprint).decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(alertSuppressionService.suppress(fingerprint))
            .extracting(result -> result.decision(), result -> result.count())
            .containsExactly(AlertDecision.DUPLICATE, 2L);
    }

    @Test
    void rejects_requests_above_the_global_per_second_limit_without_marking_them_as_duplicates() {
        assertThat(alertSuppressionService.suppress(fingerprintFor("checkout", "HighLatency")).decision())
            .isEqualTo(AlertDecision.ACCEPTED);
        assertThat(alertSuppressionService.suppress(fingerprintFor("payment", "HighErrorRate")).decision())
            .isEqualTo(AlertDecision.ACCEPTED);
        assertThat(alertSuppressionService.suppress(fingerprintFor("catalog", "HighCpu")).decision())
            .isEqualTo(AlertDecision.RATE_LIMITED);
    }

    private AlertFingerprint fingerprintFor(String service, String rule) {
        return AlertFingerprint.from(IncomingAlert.sample(service, "prod", rule, java.util.Map.of("zone", "cn-a")));
    }
}
