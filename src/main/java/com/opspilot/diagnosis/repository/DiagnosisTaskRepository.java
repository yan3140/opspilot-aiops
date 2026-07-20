package com.opspilot.diagnosis.repository;

import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Optional;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DiagnosisTaskRepository extends BaseMapper<DiagnosisTaskEntity> {

    default Optional<DiagnosisTaskEntity> selectBySourceEventId(UUID sourceEventId) {
        return Optional.ofNullable(selectOne(
            new QueryWrapper<DiagnosisTaskEntity>().eq("source_event_id", sourceEventId)
        ));
    }

    default long countBySourceEventId(UUID sourceEventId) {
        return selectCount(new QueryWrapper<DiagnosisTaskEntity>().eq("source_event_id", sourceEventId));
    }
}
