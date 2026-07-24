package com.opspilot.diagnosis.repository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

/** 诊断反馈 Mapper；幂等更新按 diagnosis_task_id + session_id 查询。 */
@Mapper
public interface DiagnosisFeedbackRepository extends BaseMapper<DiagnosisFeedbackEntity> {

    default Optional<DiagnosisFeedbackEntity> selectByDiagnosisTaskIdAndSessionId(
        Long diagnosisTaskId,
        String sessionId
    ) {
        return Optional.ofNullable(selectOne(new QueryWrapper<DiagnosisFeedbackEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId)
            .eq("session_id", sessionId)));
    }
}
