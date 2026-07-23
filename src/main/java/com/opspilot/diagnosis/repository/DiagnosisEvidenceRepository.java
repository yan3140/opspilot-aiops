package com.opspilot.diagnosis.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import org.apache.ibatis.annotations.Mapper;

/** 诊断证据 Mapper；单表写入使用 MyBatis-Plus。 */
@Mapper
public interface DiagnosisEvidenceRepository extends BaseMapper<DiagnosisEvidenceEntity> {
}
