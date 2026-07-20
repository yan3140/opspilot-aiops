package com.opspilot.alert.repository;

import com.opspilot.alert.entity.AlertEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

/** 告警表 Mapper；通用 CRUD 使用 MyBatis-Plus，简单条件查询由 Wrapper 生成。 */
@Mapper
public interface AlertRepository extends BaseMapper<AlertEntity> {

    default Optional<AlertEntity> selectByFingerprint(String fingerprint) {
        return Optional.ofNullable(selectOne(
            new QueryWrapper<AlertEntity>().eq("fingerprint", fingerprint)
        ));
    }
}
