package com.opspilot.alert.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.alert.config.AlertSuppressionProperties;
import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 真实原生 Redis 下的独立统计缓冲与原子批量取数 Lua 集成测试；仅清理本测试创建的精确 key。 */
class AlertStatsBufferServiceImplTest {

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private final Set<String> testKeys = new HashSet<>();
    private String testRunId;
    private AlertSuppressionProperties properties;
    private MutableClock mutableClock;
    private AlertSuppressionServiceImpl suppressionService;
    private AlertStatsBufferServiceImpl statsBufferService;

    @BeforeEach
    void setUp() throws IOException {
        RedisStandaloneConfiguration configuration = nativeRedisConfiguration();
        connectionFactory = new LettuceConnectionFactory(configuration);
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();

        testRunId = UUID.randomUUID().toString();
        Instant initialTime = Instant.parse("2026-12-02T12:00:00Z");
        mutableClock = new MutableClock(initialTime);
        properties = new AlertSuppressionProperties(
            100,
            Duration.ofSeconds(15),
            Duration.ofMinutes(5),
            "opspilot:test:" + testRunId + ":rate:",
            "opspilot:test:" + testRunId + ":state:",
            "opspilot:test:" + testRunId + ":stats:"
        );
        testKeys.add(properties.rateKeyPrefix() + initialTime.getEpochSecond());
        testKeys.add(properties.statsCountsKey());
        testKeys.add(properties.statsLastSeenKey());
        testKeys.add(properties.statsDirtyKey());

        AtomicInteger tokenSeq = new AtomicInteger();
        suppressionService = new AlertSuppressionServiceImpl(
            redisTemplate,
            properties,
            mutableClock,
            () -> "token-" + tokenSeq.incrementAndGet()
        );
        statsBufferService = new AlertStatsBufferServiceImpl(redisTemplate, properties, mutableClock);
    }

    @AfterEach
    void tearDown() {
        if (!testKeys.isEmpty()) {
            redisTemplate.delete(testKeys);
        }
        connectionFactory.destroy();
    }

    @Test
    void record_duplicate_accumulates_deltas_keeps_monotonic_last_seen_and_drains_in_small_batches() {
        Instant t1 = Instant.parse("2026-12-02T12:00:10Z");
        Instant t2 = Instant.parse("2026-12-02T12:00:25Z");
        Instant older = Instant.parse("2026-12-02T12:00:05Z");

        mutableClock.set(t1);
        statsBufferService.recordDuplicate(101L);
        mutableClock.set(t2);
        statsBufferService.recordDuplicate(101L);
        // 即使乱序收到更早时间戳，Redis 内记录的 last_seen 也必须保持单调不回退。
        mutableClock.set(older);
        statsBufferService.recordDuplicate(101L);

        mutableClock.set(t1);
        statsBufferService.recordDuplicate(102L);
        statsBufferService.recordDuplicate(103L);

        assertThat(statsBufferService.pendingCount()).isEqualTo(3L);

        List<AlertStatDelta> batch1 = statsBufferService.drainBatch(2);
        assertThat(batch1).hasSize(2);
        assertThat(statsBufferService.pendingCount()).isEqualTo(1L);

        List<AlertStatDelta> batch2 = statsBufferService.drainBatch(2);
        assertThat(batch2).hasSize(1);
        assertThat(statsBufferService.pendingCount()).isZero();
        assertThat(statsBufferService.drainBatch(2)).isEmpty();

        Map<Long, AlertStatDelta> byId = new HashMap<>();
        batch1.forEach(item -> byId.put(item.alertId(), item));
        batch2.forEach(item -> byId.put(item.alertId(), item));

        assertThat(byId.get(101L)).isEqualTo(new AlertStatDelta(101L, 3L, t2));
        assertThat(byId.get(102L)).isEqualTo(new AlertStatDelta(102L, 1L, t1));
        assertThat(byId.get(103L)).isEqualTo(new AlertStatDelta(103L, 1L, t1));
        assertThat(redisTemplate.opsForHash().size(properties.statsCountsKey())).isZero();
        assertThat(redisTemplate.opsForHash().size(properties.statsLastSeenKey())).isZero();
    }

    @Test
    void confirmed_hits_record_independent_stats_surviving_state_expiry_while_pending_and_rate_limit_do_not() {
        AlertFingerprint fpConfirmed = fingerprintFor("confirmed");
        AlertFingerprint fpPending = fingerprintFor("pending");

        AlertSuppressionResult lease = suppressionService.suppress(fpConfirmed);
        assertThat(suppressionService.confirm(fpConfirmed, lease.leaseToken(), 42L)).isTrue();

        Instant hit1Time = Instant.parse("2026-12-02T12:00:01Z");
        mutableClock.set(hit1Time);
        testKeys.add(properties.rateKeyPrefix() + hit1Time.getEpochSecond());
        AlertSuppressionResult dup1 = suppressionService.suppress(fpConfirmed);
        assertThat(dup1.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(dup1.statsRecorded()).isTrue();

        Instant hit2Time = Instant.parse("2026-12-02T12:00:02Z");
        mutableClock.set(hit2Time);
        testKeys.add(properties.rateKeyPrefix() + hit2Time.getEpochSecond());
        AlertSuppressionResult dup2 = suppressionService.suppress(fpConfirmed);
        assertThat(dup2.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(dup2.statsRecorded()).isTrue();

        // PENDING 与 RATE_LIMITED 均不得写入统计增量。
        suppressionService.suppress(fpPending);
        assertThat(suppressionService.suppress(fpPending).decision()).isEqualTo(AlertDecision.PENDING);

        AlertSuppressionProperties strictLimitProps = new AlertSuppressionProperties(
            1,
            Duration.ofSeconds(15),
            Duration.ofMinutes(5),
            properties.rateKeyPrefix(),
            properties.stateKeyPrefix(),
            properties.statsKeyPrefix()
        );
        Instant limitTime = Instant.parse("2026-12-02T12:00:09Z");
        testKeys.add(properties.rateKeyPrefix() + limitTime.getEpochSecond());
        AlertSuppressionServiceImpl strictService = new AlertSuppressionServiceImpl(
            redisTemplate,
            strictLimitProps,
            Clock.fixed(limitTime, ZoneOffset.UTC),
            () -> "strict-token"
        );
        assertThat(strictService.suppress(fingerprintFor("rl-1")).decision()).isEqualTo(AlertDecision.ACCEPTED);
        assertThat(strictService.suppress(fpConfirmed).decision()).isEqualTo(AlertDecision.RATE_LIMITED);

        // 即使 5 分钟状态 key 到期删除，独立待刷库统计仍完整保留。
        redisTemplate.delete(suppressionService.stateKey(fpConfirmed));
        List<AlertStatDelta> drained = statsBufferService.drainBatch(10);
        assertThat(drained).containsExactly(new AlertStatDelta(42L, 2L, hit2Time));
    }

    @Test
    void corrupted_stats_key_never_breaks_confirmed_duplicate_202_decision() {
        AlertFingerprint fingerprint = fingerprintFor("corrupted-stats");
        AlertSuppressionResult lease = suppressionService.suppress(fingerprint);
        assertThat(suppressionService.confirm(fingerprint, lease.leaseToken(), 77L)).isTrue();

        // 故意用 String 污染 stats counts Hash key，模拟统计结构异常。
        redisTemplate.opsForValue().set(properties.statsCountsKey(), "corrupted-string");

        AlertSuppressionResult duplicate = suppressionService.suppress(fingerprint);
        assertThat(duplicate.decision()).isEqualTo(AlertDecision.DUPLICATE);
        assertThat(duplicate.alertId()).isEqualTo(77L);
        assertThat(duplicate.statsRecorded()).isFalse();
    }

    @Test
    void concurrent_increments_and_atomic_drains_lose_zero_increments() throws Exception {
        int writers = 8;
        int incrementsPerWriter = 40;
        int expectedTotal = writers * incrementsPerWriter;

        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writersDone = new AtomicBoolean(false);
        AtomicLong drainedTotal = new AtomicLong(0);

        try (ExecutorService pool = Executors.newFixedThreadPool(writers + 2)) {
            List<Future<?>> writerFutures = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                writerFutures.add(pool.submit(() -> {
                    try {
                        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(exception);
                    }
                    for (int i = 0; i < incrementsPerWriter; i++) {
                        statsBufferService.recordDuplicate(500L);
                    }
                }));
            }

            Future<?> drainer1 = pool.submit(() -> drainWhileActive(start, writersDone, drainedTotal));
            Future<?> drainer2 = pool.submit(() -> drainWhileActive(start, writersDone, drainedTotal));

            start.countDown();
            for (Future<?> future : writerFutures) {
                future.get(20, TimeUnit.SECONDS);
            }
            writersDone.set(true);
            drainer1.get(20, TimeUnit.SECONDS);
            drainer2.get(20, TimeUnit.SECONDS);

            // 最后再收口一次，确保所有剩余待刷增量均已取出。
            for (AlertStatDelta remaining : statsBufferService.drainBatch(10)) {
                drainedTotal.addAndGet(remaining.delta());
            }

            assertThat(drainedTotal.get()).isEqualTo(expectedTotal);
            assertThat(statsBufferService.pendingCount()).isZero();
        }
    }

    private void drainWhileActive(CountDownLatch start, AtomicBoolean writersDone, AtomicLong drainedTotal) {
        try {
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            while (!writersDone.get()) {
                for (AlertStatDelta delta : statsBufferService.drainBatch(10)) {
                    drainedTotal.addAndGet(delta.delta());
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private AlertFingerprint fingerprintFor(String service) {
        AlertFingerprint fingerprint = AlertFingerprint.from(IncomingAlert.sample(
            service + "-" + testRunId,
            "prod",
            "HighLatency",
            Map.of("zone", "cn-a")
        ));
        testKeys.add(properties.stateKeyPrefix() + fingerprint.value());
        return fingerprint;
    }

    private RedisStandaloneConfiguration nativeRedisConfiguration() throws IOException {
        Properties props = new Properties();
        Path envFile = Path.of(".env");
        if (Files.exists(envFile)) {
            try (InputStream input = Files.newInputStream(envFile)) {
                props.load(input);
            }
        }
        String password = System.getenv("OPSPILOT_REDIS_PASSWORD");
        if (password == null || password.isBlank()) {
            password = props.getProperty("OPSPILOT_REDIS_PASSWORD");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("原生 Redis 测试需要在 .env 配置 OPSPILOT_REDIS_PASSWORD");
        }
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration("192.168.25.129", 6379);
        configuration.setPassword(RedisPassword.of(password));
        return configuration;
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void set(Instant next) {
            current.set(next);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
