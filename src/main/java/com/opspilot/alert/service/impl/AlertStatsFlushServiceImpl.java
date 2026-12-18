package com.opspilot.alert.service.impl;

import com.opspilot.alert.config.AlertStatsFlushProperties;
import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.dto.AlertStatsFlushResult;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertStatsBufferService;
import com.opspilot.alert.service.AlertStatsFlushService;
import com.opspilot.observability.support.OpsPilotMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 重复告警异步统计刷库实现。
 * <p>不在外层包裹跨 Redis 与数据库的事务：每次先原子从 Redis 弹出小批次，再按 alertId 升序执行单条
 * PostgreSQL 批量 UPDATE；若刷库失败，按首版策略接受该批次少计、记录失败指标与日志，绝不将未知提交结果的批次重新放回 Redis。</p>
 */
@Service
public class AlertStatsFlushServiceImpl implements AlertStatsFlushService {

    private static final Logger LOG = LoggerFactory.getLogger(AlertStatsFlushServiceImpl.class);

    private final AlertStatsBufferService statsBufferService;
    private final AlertRepository alertRepository;
    private final AlertStatsFlushProperties flushProperties;
    private final OpsPilotMetrics metrics;
    private final Clock clock;

    @Autowired
    public AlertStatsFlushServiceImpl(
        AlertStatsBufferService statsBufferService,
        AlertRepository alertRepository,
        AlertStatsFlushProperties flushProperties,
        OpsPilotMetrics metrics
    ) {
        this(statsBufferService, alertRepository, flushProperties, metrics, Clock.systemUTC());
    }

    public AlertStatsFlushServiceImpl(
        AlertStatsBufferService statsBufferService,
        AlertRepository alertRepository,
        AlertStatsFlushProperties flushProperties,
        OpsPilotMetrics metrics,
        Clock clock
    ) {
        this.statsBufferService = Objects.requireNonNull(statsBufferService, "statsBufferService must not be null");
        this.alertRepository = Objects.requireNonNull(alertRepository, "alertRepository must not be null");
        this.flushProperties = Objects.requireNonNull(flushProperties, "flushProperties must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /** 定时调度入口；启动后先等待一个周期再首次刷库，测试可关闭自动触发并显式调用 flushPending。 */
    @Scheduled(
        initialDelayString = "${opspilot.alert.stats-flush.interval:15s}",
        fixedDelayString = "${opspilot.alert.stats-flush.interval:15s}"
    )
    public void scheduledFlush() {
        if (!flushProperties.enabled()) {
            return;
        }
        flushPending();
    }

    @Override
    public AlertStatsFlushResult flushPending() {
        int batchesFlushed = 0;
        int alertsUpdated = 0;
        long totalDelta = 0L;
        boolean failed = false;
        boolean drainFailed = false;

        int batchSize = flushProperties.batchSize();
        int maxBatches = flushProperties.maxBatchesPerRun();

        for (int batchIndex = 0; batchIndex < maxBatches; batchIndex++) {
            List<AlertStatDelta> drained;
            try {
                drained = statsBufferService.drainBatch(batchSize);
            } catch (RuntimeException drainFailure) {
                metrics.recordAlertStatsFlushFailure("drain", drainFailure);
                LOG.warn("从 Redis 原子取走待刷库告警统计失败，等待下次调度重试", drainFailure);
                failed = true;
                drainFailed = true;
                break;
            }
            if (drained.isEmpty()) {
                break;
            }

            // 按 alertId 升序排序以稳定数据库行锁获取顺序，避免多实例并发刷库死锁。
            List<AlertStatDelta> ordered = drained.stream()
                .sorted(Comparator.comparing(AlertStatDelta::alertId))
                .toList();
            long batchDelta = ordered.stream().mapToLong(AlertStatDelta::delta).sum();
            Instant now = Instant.now(clock);
            Instant oldestEvent = ordered.stream()
                .map(AlertStatDelta::lastSeenAt)
                .min(Instant::compareTo)
                .orElse(now);
            Duration maxLag = Duration.between(oldestEvent, now);
            if (maxLag.isNegative()) {
                maxLag = Duration.ZERO;
            }

            try {
                alertRepository.batchIncrementOccurrenceStats(ordered);
            } catch (RuntimeException persistFailure) {
                // 首版策略：原子取走后提交结果未知，不重放同一批，接受本次少计并保持可观测。
                metrics.recordAlertStatsFlushFailure("persist", persistFailure);
                LOG.warn(
                    "告警统计批量刷库失败，按首版策略接受本批次少计（不重放）: alerts={}, totalDelta={}",
                    ordered.size(),
                    batchDelta,
                    persistFailure
                );
                failed = true;
                break;
            }

            batchesFlushed++;
            alertsUpdated += ordered.size();
            totalDelta += batchDelta;
            metrics.recordAlertStatsFlushed(ordered.size(), batchDelta, maxLag);

            if (drained.size() < batchSize) {
                break;
            }
        }

        if (!drainFailed) {
            refreshPendingGaugeQuietly();
        }

        return new AlertStatsFlushResult(batchesFlushed, alertsUpdated, totalDelta, failed);
    }

    private void refreshPendingGaugeQuietly() {
        try {
            metrics.updateAlertStatsPending(statsBufferService.pendingCount());
        } catch (RuntimeException exception) {
            LOG.warn("刷新告警统计待刷库积压指标失败", exception);
        }
    }
}
