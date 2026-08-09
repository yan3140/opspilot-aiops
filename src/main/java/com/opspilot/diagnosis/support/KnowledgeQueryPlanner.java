package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.knowledge.core.retrieval.RetrievalMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 把告警语义和运行时症状拆成少量、可重复的检索请求。
 *
 * <p>这里故意不调用模型改写查询：确定性规划更容易压测、回归和解释。原始指标/日志只在内存中
 * 提取最多三条限长片段，不会被写入知识库，也不会随日志量无限放大检索成本。</p>
 */
@Component
public class KnowledgeQueryPlanner {

    private static final int MAX_EVIDENCE_PER_SOURCE = 3;
    private static final int MAX_SYMPTOM_QUERY_CHARS = 320;
    private static final int MAX_COMPOSITE_QUERY_CHARS = 640;

    public List<PlannedQuery> plan(ToolInput input) {
        AlertProfile profile = input.alertProfile();
        String alertQuery = normalize(String.join(" ",
            profile.service(), profile.ruleName(), profile.environment()));
        String metricSymptoms = symptoms(input.priorResults(), EvidenceBundle.EvidenceSource.PROMETHEUS);
        String logSymptoms = symptoms(input.priorResults(), EvidenceBundle.EvidenceSource.LOKI);

        var queries = new LinkedHashMap<String, PlannedQuery>();
        add(queries, new PlannedQuery(QueryType.ALERT, alertQuery, RetrievalMode.AUTO, 1.0));
        if (!metricSymptoms.isBlank()) {
            add(queries, new PlannedQuery(
                QueryType.METRIC,
                clip(normalize(profile.service() + " " + metricSymptoms), MAX_SYMPTOM_QUERY_CHARS),
                RetrievalMode.HYBRID,
                1.0
            ));
        }
        if (!logSymptoms.isBlank()) {
            add(queries, new PlannedQuery(
                QueryType.LOG,
                clip(normalize(profile.service() + " " + logSymptoms), MAX_SYMPTOM_QUERY_CHARS),
                RetrievalMode.HYBRID,
                1.0
            ));
        }
        if (!metricSymptoms.isBlank() || !logSymptoms.isBlank()) {
            add(queries, new PlannedQuery(
                QueryType.COMPOSITE,
                clip(normalize(alertQuery + " " + metricSymptoms + " " + logSymptoms), MAX_COMPOSITE_QUERY_CHARS),
                RetrievalMode.HYBRID,
                1.2
            ));
        }
        return List.copyOf(queries.values());
    }

    private String symptoms(List<ToolResult> results, EvidenceBundle.EvidenceSource source) {
        var fragments = new ArrayList<String>();
        for (var result : results) {
            if (result.status() != ToolResult.Status.SUCCEEDED) {
                continue;
            }
            for (var evidence : result.evidence()) {
                if (evidence.source() == source && fragments.size() < MAX_EVIDENCE_PER_SOURCE) {
                    fragments.add(normalize(evidence.sourceReference() + " " + evidence.content()));
                }
            }
        }
        return String.join(" ", fragments);
    }

    private void add(LinkedHashMap<String, PlannedQuery> queries, PlannedQuery query) {
        if (!query.query().isBlank()) {
            queries.putIfAbsent(query.query().toLowerCase(Locale.ROOT), query);
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    private String clip(String value, int maxChars) {
        return value.length() <= maxChars ? value : value.substring(0, maxChars).trim();
    }

    public enum QueryType {
        ALERT,
        METRIC,
        LOG,
        COMPOSITE
    }

    public record PlannedQuery(QueryType type, String query, RetrievalMode mode, double weight) {
    }
}
