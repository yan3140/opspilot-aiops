package com.opspilot.diagnosis.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import com.opspilot.shared.persistence.JsonbTypeHandler;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 诊断最终报告落库实体；JSONB 字段保存结构化根因、动作和引用。 */
@TableName(value = "diagnosis_result", autoResultMap = true)
public class DiagnosisResultEntity {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diagnosisTaskId;

    private String summary;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<Map<String, Object>> rootCauses;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<String> evidenceIds;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<Map<String, Object>> actions;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<Map<String, Object>> citations;

    private Double confidence;

    private Instant createdAt;

    protected DiagnosisResultEntity() {
    }

    public static DiagnosisResultEntity from(Long diagnosisTaskId, AgentDiagnosisOutput output) {
        var entity = new DiagnosisResultEntity();
        entity.diagnosisTaskId = diagnosisTaskId;
        entity.summary = output.summary();
        entity.rootCauses = output.rootCauses().stream()
            .map(value -> OBJECT_MAPPER.convertValue(value, MAP_TYPE))
            .toList();
        entity.evidenceIds = output.rootCauses().stream()
            .map(ScoredHypothesis::hypothesis)
            .flatMap(hypothesis -> hypothesis.supportingEvidenceRefs().stream())
            .distinct()
            .toList();
        entity.actions = output.recommendedActions().stream()
            .map(value -> OBJECT_MAPPER.convertValue(value, MAP_TYPE))
            .toList();
        entity.citations = citationMap(output);
        entity.confidence = output.confidence();
        entity.createdAt = Instant.now();
        return entity;
    }

    /**
     * 引用映射必须和模型输出一起落库，否则详情页虽然有证据和引用字段，却无法跳回证据链。
     * 这里不保存原始证据正文，只保存稳定的 evidenceId 和来源前缀，正文仍由 evidence 表提供。
     */
    private static List<Map<String, Object>> citationMap(AgentDiagnosisOutput output) {
        var references = new LinkedHashSet<String>();
        output.rootCauses().forEach(scored -> {
            references.addAll(scored.hypothesis().supportingEvidenceRefs());
            references.addAll(scored.hypothesis().contradictingEvidenceRefs());
        });
        output.recommendedActions().forEach(action -> references.addAll(action.evidenceRefs()));
        return references.stream().map(DiagnosisResultEntity::citation).toList();
    }

    private static Map<String, Object> citation(String evidenceId) {
        int separator = evidenceId.indexOf(':');
        String source = separator > 0 ? evidenceId.substring(0, separator) : "unknown";
        return Map.of("evidenceId", evidenceId, "source", source);
    }

    public Long id() {
        return id;
    }

    public Long diagnosisTaskId() {
        return diagnosisTaskId;
    }

    public String summary() {
        return summary;
    }

    public List<Map<String, Object>> rootCauses() {
        return List.copyOf(rootCauses);
    }

    public List<String> evidenceIds() {
        return List.copyOf(evidenceIds);
    }

    public List<Map<String, Object>> actions() {
        return List.copyOf(actions);
    }

    public List<Map<String, Object>> citations() {
        return List.copyOf(citations);
    }

    public Double confidence() {
        return confidence;
    }

    public Instant createdAt() {
        return createdAt;
    }
}
