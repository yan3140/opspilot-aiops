package com.opspilot.diagnosis.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

/** 诊断反馈实体；同一 diagnosis + session 只保留一份最新反馈，用于后续评测集和 memory 优化。 */
@TableName("diagnosis_feedback")
public class DiagnosisFeedbackEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diagnosisTaskId;

    private String sessionId;

    private Rating rating;

    private String comment;

    private Instant createdAt;

    private Instant updatedAt;

    protected DiagnosisFeedbackEntity() {
    }

    public static DiagnosisFeedbackEntity create(
        Long diagnosisTaskId,
        String sessionId,
        Rating rating,
        String comment
    ) {
        var entity = new DiagnosisFeedbackEntity();
        entity.diagnosisTaskId = diagnosisTaskId;
        entity.sessionId = sessionId;
        entity.rating = rating;
        entity.comment = comment;
        entity.createdAt = Instant.now();
        entity.updatedAt = entity.createdAt;
        return entity;
    }

    public void update(Rating nextRating, String nextComment) {
        rating = nextRating;
        comment = nextComment;
        updatedAt = Instant.now();
    }

    public Long id() {
        return id;
    }

    public Long diagnosisTaskId() {
        return diagnosisTaskId;
    }

    public String sessionId() {
        return sessionId;
    }

    public Rating rating() {
        return rating;
    }

    public String comment() {
        return comment;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public enum Rating {
        HELPFUL,
        NOT_HELPFUL
    }
}
