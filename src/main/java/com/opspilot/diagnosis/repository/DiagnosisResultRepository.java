package com.opspilot.diagnosis.repository;

import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

/** 诊断报告 Mapper；JSONB 字段由统一 TypeHandler 转换。 */
@Mapper
public interface DiagnosisResultRepository extends BaseMapper<DiagnosisResultEntity> {

    default Optional<DiagnosisResultEntity> selectByDiagnosisTaskId(Long diagnosisTaskId) {
        return Optional.ofNullable(selectOne(new QueryWrapper<DiagnosisResultEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId)));
    }
}
