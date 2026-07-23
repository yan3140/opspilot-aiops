package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class AgentTestFixtures {

    public static final Instant BASE_TIME = Instant.parse("2026-07-20T02:00:00Z");

    private AgentTestFixtures() {
    }

    public static AlertProfile profile() {
        return new AlertProfile(
            123L,
            "checkout",
            "prod",
            "HighLatency",
            Map.of("severity", "critical", "trace_id", "trace-42"),
            BASE_TIME.minusSeconds(600),
            BASE_TIME
        );
    }

    public static EvidenceBundle.EvidenceRecord metric(String id) {
        return new EvidenceBundle.EvidenceRecord(
            id,
            EvidenceBundle.EvidenceSource.PROMETHEUS,
            BASE_TIME.minusSeconds(60),
            "http-latency-p95",
            "p95 latency 0.95 timeout",
            Map.of("instance", "checkout-01")
        );
    }

    public static EvidenceBundle.EvidenceRecord log(String id) {
        return new EvidenceBundle.EvidenceRecord(
            id,
            EvidenceBundle.EvidenceSource.LOKI,
            BASE_TIME.minusSeconds(30),
            "service-error-logs",
            "RedisTimeoutException connection acquisition timeout",
            Map.of("level", "ERROR")
        );
    }

    public static EvidenceBundle.EvidenceRecord knowledge(String id) {
        return new EvidenceBundle.EvidenceRecord(
            id,
            EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE,
            BASE_TIME.minusSeconds(10),
            "redis-runbook.md#排查:0",
            "Redis 连接池耗尽会导致接口 p95 延迟升高",
            Map.of("title", "Redis 排障手册")
        );
    }

    public static EvidenceBundle fullBundle() {
        var profile = profile();
        return new EvidenceBundle(
            profile,
            List.of(
                new EvidenceBundle.EvidenceRecord(
                    "alert:A1",
                    EvidenceBundle.EvidenceSource.ALERT,
                    BASE_TIME,
                    "HighLatency",
                    "service=checkout environment=prod rule=HighLatency",
                    Map.of()
                ),
                metric("metric:M1"),
                log("log:L1"),
                knowledge("knowledge:K1")
            ),
            List.of(
                ToolResult.success("metric.query", List.of(metric("metric:M1")), BASE_TIME, BASE_TIME),
                ToolResult.success("log.search", List.of(log("log:L1")), BASE_TIME, BASE_TIME),
                ToolResult.success("knowledge.search", List.of(knowledge("knowledge:K1")), BASE_TIME, BASE_TIME)
            )
        );
    }
}
