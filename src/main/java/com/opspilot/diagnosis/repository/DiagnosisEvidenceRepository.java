package com.opspilot.diagnosis.repository;

import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

/** 诊断证据 Mapper；单表写入使用 MyBatis-Plus。 */
@Mapper
public interface DiagnosisEvidenceRepository extends BaseMapper<DiagnosisEvidenceEntity> {

    default List<DiagnosisEvidenceEntity> selectByDiagnosisTaskId(Long diagnosisTaskId) {
        return selectList(new QueryWrapper<DiagnosisEvidenceEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId)
            .orderByAsc("sequence_number"));
    }
}
