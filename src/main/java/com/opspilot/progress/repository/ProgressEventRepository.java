package com.opspilot.progress.repository;

import com.opspilot.progress.entity.ProgressEventEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ProgressEventRepository extends BaseMapper<ProgressEventEntity> {

    default long countByDiagnosisTaskId(Long diagnosisTaskId) {
        return selectCount(new QueryWrapper<ProgressEventEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId));
    }
}
