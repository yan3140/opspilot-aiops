package com.opspilot.diagnosis.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import org.apache.ibatis.annotations.Mapper;

/** 诊断报告 Mapper；JSONB 字段由统一 TypeHandler 转换。 */
@Mapper
public interface DiagnosisResultRepository extends BaseMapper<DiagnosisResultEntity> {
}
