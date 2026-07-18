package com.opspilot.alert.infra;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.application.AlertDecision;
import com.opspilot.alert.domain.AlertFingerprint;
import com.opspilot.alert.domain.IncomingAlert;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RedisAlertSuppressionAdapterTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private RedisAlertSuppressionAdapter adapter;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        StringRedisTemplate redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        adapter = new RedisAlertSuppressionAdapter(redisTemplate, 2, Duration.ofMinutes(5));
    }

    @AfterEach
    void tearDown() {
        connectionFactory.getConnection().serverCommands().flushAll();
        connectionFactory.destroy();
    }

    @Test
    void accepts_the_first_fingerprint_and_marks_a_window_duplicate_with_an_incremented_count() {
        AlertFingerprint fingerprint = fingerprintFor("checkout", "HighLatency");

        assertThat(adapter.suppress(fingerprint).decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(adapter.suppress(fingerprint))
            .extracting(result -> result.decision(), result -> result.count())
            .containsExactly(AlertDecision.DUPLICATE, 2L);
    }

    @Test
    void rejects_requests_above_the_global_per_second_limit_without_marking_them_as_duplicates() {
        assertThat(adapter.suppress(fingerprintFor("checkout", "HighLatency")).decision())
            .isEqualTo(AlertDecision.ACCEPTED);
        assertThat(adapter.suppress(fingerprintFor("payment", "HighErrorRate")).decision())
            .isEqualTo(AlertDecision.ACCEPTED);
        assertThat(adapter.suppress(fingerprintFor("catalog", "HighCpu")).decision())
            .isEqualTo(AlertDecision.RATE_LIMITED);
    }

    private AlertFingerprint fingerprintFor(String service, String rule) {
        return AlertFingerprint.from(IncomingAlert.sample(service, "prod", rule, java.util.Map.of("zone", "cn-a")));
    }
}
