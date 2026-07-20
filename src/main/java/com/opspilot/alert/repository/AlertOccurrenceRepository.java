package com.opspilot.alert.repository;

import com.opspilot.alert.entity.AlertOccurrenceEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AlertOccurrenceRepository extends BaseMapper<AlertOccurrenceEntity> {
}
