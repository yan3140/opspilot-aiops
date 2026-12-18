package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertStatsFlushResult;

/** 后台定时将 Redis 聚合的重复告警增量异步批量合并回 PostgreSQL。 */
public interface AlertStatsFlushService {

    /** 从 Redis 原子取走待刷库小批次并合并更新 PostgreSQL；失败时记录指标并接受少计，不抛异常阻塞调度。 */
    AlertStatsFlushResult flushPending();
}
