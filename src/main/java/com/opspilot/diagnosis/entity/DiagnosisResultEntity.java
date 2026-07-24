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
        entity.citations = List.of();
        entity.confidence = output.confidence();
        entity.createdAt = Instant.now();
        return entity;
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
