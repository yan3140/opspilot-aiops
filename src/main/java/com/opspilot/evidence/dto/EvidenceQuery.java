package com.opspilot.evidence.dto;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 受控证据查询上下文。
 * 调用方只能提供业务维度和时间范围，不能传入任意 PromQL、LogQL 或命令文本。
 */
public record EvidenceQuery(
    String service,
    String environment,
    String traceId,
    Instant start,
    Instant end
) {

    public EvidenceQuery {
        if (service == null || service.isBlank()) {
            throw new IllegalArgumentException("service 不能为空");
        }
        if (environment == null || environment.isBlank()) {
            throw new IllegalArgumentException("environment 不能为空");
        }
        Objects.requireNonNull(start, "查询开始时间不能为空");
        Objects.requireNonNull(end, "查询结束时间不能为空");
        Duration window = Duration.between(start, end);
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("查询结束时间必须晚于开始时间");
        }
        if (window.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalArgumentException("证据查询时间范围不能超过 30 分钟");
        }
    }
}
