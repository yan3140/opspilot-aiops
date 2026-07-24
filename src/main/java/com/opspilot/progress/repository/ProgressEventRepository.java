package com.opspilot.progress.repository;

import com.opspilot.progress.entity.ProgressEventEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ProgressEventRepository extends BaseMapper<ProgressEventEntity> {

    default long countByDiagnosisTaskId(Long diagnosisTaskId) {
        return selectCount(new QueryWrapper<ProgressEventEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId));
    }

    default List<ProgressEventEntity> selectByDiagnosisTaskIdAfter(Long diagnosisTaskId, Long lastSequenceNumber) {
        return selectList(new QueryWrapper<ProgressEventEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId)
            .gt("sequence_number", lastSequenceNumber == null ? 0L : lastSequenceNumber)
            .orderByAsc("sequence_number"));
    }

    default List<ProgressEventEntity> selectByDiagnosisTaskId(Long diagnosisTaskId) {
        return selectByDiagnosisTaskIdAfter(diagnosisTaskId, 0L);
    }

    default Optional<ProgressEventEntity> selectLatestByDiagnosisTaskId(Long diagnosisTaskId) {
        return selectList(new QueryWrapper<ProgressEventEntity>()
            .eq("diagnosis_task_id", diagnosisTaskId)
            .orderByDesc("sequence_number")
            .last("limit 1"))
            .stream()
            .findFirst();
    }
}
