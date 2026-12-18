package com.opspilot.alert.dto;

/**
 * Redis 入口原子脚本决策结果。
 * <ul>
 *   <li>{@code ACCEPTED}：携带本次租约 {@code leaseToken}，允许进入 PostgreSQL 幂等查建并在提交后回填。</li>
 *   <li>{@code DUPLICATE}：已确认命中缓存，携带可信 {@code alertId}，接入线程零 SQL 返回 202；
 *       {@code statsRecorded} 标记本次独立统计累加是否成功（失败仅观测，不影响 202）。</li>
 *   <li>{@code PENDING} / {@code RATE_LIMITED}：直接拦截，不触达 PostgreSQL，不计入统计。</li>
 * </ul>
 */
public record AlertSuppressionResult(
    AlertDecision decision,
    long count,
    long ttlMillis,
    String leaseToken,
    Long alertId,
    boolean statsRecorded
) {

    public AlertSuppressionResult {
        if (decision == null) {
            throw new IllegalArgumentException("decision must not be null");
        }
        if (decision == AlertDecision.ACCEPTED && (leaseToken == null || leaseToken.isBlank())) {
            throw new IllegalArgumentException("ACCEPTED decision requires a non-blank leaseToken");
        }
        if (decision == AlertDecision.DUPLICATE && alertId == null) {
            throw new IllegalArgumentException("DUPLICATE decision requires a non-null alertId");
        }
    }

    public static AlertSuppressionResult accepted(long count, long ttlMillis, String leaseToken) {
        return new AlertSuppressionResult(AlertDecision.ACCEPTED, count, ttlMillis, leaseToken, null, true);
    }

    public static AlertSuppressionResult pending(long count, long ttlMillis) {
        return new AlertSuppressionResult(AlertDecision.PENDING, count, ttlMillis, null, null, true);
    }

    public static AlertSuppressionResult confirmedDuplicate(long count, long ttlMillis, Long alertId) {
        return confirmedDuplicate(count, ttlMillis, alertId, true);
    }

    public static AlertSuppressionResult confirmedDuplicate(
        long count,
        long ttlMillis,
        Long alertId,
        boolean statsRecorded
    ) {
        return new AlertSuppressionResult(AlertDecision.DUPLICATE, count, ttlMillis, null, alertId, statsRecorded);
    }

    public static AlertSuppressionResult rateLimited(long count, long ttlMillis) {
        return new AlertSuppressionResult(AlertDecision.RATE_LIMITED, count, ttlMillis, null, null, true);
    }
}
