package com.opspilot.diagnosis.tool.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosisToolTest {

    @Test
    void wraps_metric_log_and_knowledge_clients_as_tool_results() {
        var input = new ToolInput(com.opspilot.diagnosis.support.AgentTestFixtures.profile());

        var metric = new MetricEvidenceTool(query -> List.of(new EvidenceItem(
            EvidenceItem.SourceType.PROMETHEUS,
            "http-latency-p95",
            query.end(),
            "0.95",
            Map.of("service", query.service())
        ))).execute(input);
        var log = new LogEvidenceTool(query -> List.of(new EvidenceItem(
            EvidenceItem.SourceType.LOKI,
            "service-error-logs",
            query.end(),
            "RedisTimeoutException",
            Map.of("trace", query.traceId())
        ))).execute(input);
        KnowledgeRetriever retriever = query -> List.of(new KnowledgeCitation(
            1, "Redis 手册", "redis.md", "连接池", 0, "连接池耗尽排查", 0.9
        ));
        var knowledge = new KnowledgeSearchTool(retriever).execute(input);

        assertThat(metric.evidence()).hasSize(1);
        assertThat(log.evidence()).hasSize(1);
        assertThat(knowledge.evidence()).hasSize(1);
        assertThat(metric.status()).isEqualTo(log.status()).isEqualTo(knowledge.status()).isEqualTo(com.opspilot.diagnosis.tool.ToolResult.Status.SUCCEEDED);
    }
}
