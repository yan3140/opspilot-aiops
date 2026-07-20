package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.core.StringRedisTemplate;

class AlertSuppressionServiceImplTest {

    private static final long FIXED_EPOCH_SECOND = Instant.parse("2026-07-18T15:00:00Z").getEpochSecond();

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private AlertSuppressionServiceImpl alertSuppressionService;
    private final Set<String> testKeys = new HashSet<>();
    private String testRunId;

    @BeforeEach
    void setUp() throws IOException {
        RedisStandaloneConfiguration configuration = nativeRedisConfiguration();
        connectionFactory = new LettuceConnectionFactory(configuration);
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        testRunId = UUID.randomUUID().toString();
        testKeys.add("opspilot:alerts:rate:" + FIXED_EPOCH_SECOND);
        redisTemplate.delete(testKeys);
        alertSuppressionService = new AlertSuppressionServiceImpl(
            redisTemplate,
            2,
            Duration.ofMinutes(5),
            Clock.fixed(Instant.parse("2026-07-18T15:00:00Z"), ZoneOffset.UTC)
        );
    }

    @AfterEach
    void tearDown() {
        // 原生 Redis 可能承载开发数据，只删除本测试创建的精确 key，禁止 FLUSHALL。
        redisTemplate.delete(testKeys);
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
        AlertFingerprint fingerprint = AlertFingerprint.from(IncomingAlert.sample(
            service + "-" + testRunId,
            "prod",
            rule,
            java.util.Map.of("zone", "cn-a")
        ));
        testKeys.add("opspilot:alerts:fingerprint:" + fingerprint.value());
        return fingerprint;
    }

    private RedisStandaloneConfiguration nativeRedisConfiguration() throws IOException {
        Properties properties = new Properties();
        Path envFile = Path.of(".env");
        if (Files.exists(envFile)) {
            try (InputStream input = Files.newInputStream(envFile)) {
                properties.load(input);
            }
        }
        String password = System.getenv("OPSPILOT_REDIS_PASSWORD");
        if (password == null || password.isBlank()) {
            password = properties.getProperty("OPSPILOT_REDIS_PASSWORD");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("原生 Redis 测试需要在 .env 配置 OPSPILOT_REDIS_PASSWORD");
        }
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration("192.168.25.129", 6379);
        configuration.setPassword(RedisPassword.of(password));
        return configuration;
    }
}
