package com.opspilot.diagnosis.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import java.time.Instant;

/** 诊断证据落库实体；保存短证据编号、来源和原始内容，便于报告追溯。 */
@TableName("diagnosis_evidence")
public class DiagnosisEvidenceEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diagnosisTaskId;

    private Long sequenceNumber;

    private String sourceType;

    private String sourceReference;

    private String content;

    private Instant createdAt;

    protected DiagnosisEvidenceEntity() {
    }

    public static DiagnosisEvidenceEntity from(
        Long diagnosisTaskId,
        long sequenceNumber,
        EvidenceBundle.EvidenceRecord evidence
    ) {
        var entity = new DiagnosisEvidenceEntity();
        entity.diagnosisTaskId = diagnosisTaskId;
        entity.sequenceNumber = sequenceNumber;
        entity.sourceType = evidence.source().name() + ":" + evidence.evidenceId();
        entity.sourceReference = evidence.sourceReference();
        entity.content = evidence.content();
        entity.createdAt = Instant.now();
        return entity;
    }

    public Long id() {
        return id;
    }

    public Long diagnosisTaskId() {
        return diagnosisTaskId;
    }

    public Long sequenceNumber() {
        return sequenceNumber;
    }

    public String sourceType() {
        return sourceType;
    }

    public String sourceReference() {
        return sourceReference;
    }

    public String content() {
        return content;
    }

    public Instant createdAt() {
        return createdAt;
    }
}
