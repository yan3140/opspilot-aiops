package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertStatDelta;
import java.util.List;

/** Redis 独立待刷库告警统计缓冲接口；与 5 分钟状态 key 解耦，支持原子批量弹出。 */
public interface AlertStatsBufferService {

    /** 记录一次重复告警增量与单调最近接收时间（用于缓存过期或回填恢复命中既有告警的场景）。 */
    void recordDuplicate(Long alertId);

    /** 原子弹出并取走最多 {@code batchSize} 条待刷库告警增量，避免读删间隙丢失并发新增量。 */
    List<AlertStatDelta> drainBatch(int batchSize);

    /** 查询当前待刷库的不同告警数量（dirty Set 大小），供观测统计滞后与积压。 */
    long pendingCount();
}
