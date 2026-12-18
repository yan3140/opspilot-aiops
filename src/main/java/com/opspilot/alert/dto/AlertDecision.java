package com.opspilot.alert.dto;

/** Redis 入口脚本对告警请求的原子判定结果。 */
public enum AlertDecision {
    /** 首次到达或缓存失效后获得写库租约（Redis 已置为 PENDING + token）。 */
    ACCEPTED,
    /** 另一请求正持有该指纹的 PENDING 写库租约，接入层应返回可重试的 503。 */
    PENDING,
    /** 命中已确认缓存（Redis 为 CONFIRMED + alertId），接入层零 SQL 直接返回 202。 */
    DUPLICATE,
    /** 超出全局每秒限流阈值，接入层返回 429。 */
    RATE_LIMITED
}
