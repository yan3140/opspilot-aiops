package com.opspilot.alert.repository;

import com.opspilot.alert.dto.AlertStatDelta;
import com.opspilot.alert.entity.AlertEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 告警表 Mapper；通用 CRUD 使用 MyBatis-Plus，PostgreSQL 冲突幂等与批量统计 SQL 由 XML 管理。 */
@Mapper
public interface AlertRepository extends BaseMapper<AlertEntity> {

    default Optional<AlertEntity> selectByFingerprint(String fingerprint) {
        return Optional.ofNullable(selectOne(
            new QueryWrapper<AlertEntity>().eq("fingerprint", fingerprint)
        ));
    }

    /**
     * 依赖 UNIQUE(fingerprint) 幂等插入告警。
     * 仅实际插入成功时返回自增 id；发生指纹冲突时返回 null，由上层在 READ COMMITTED 下查询已有 id。
     */
    Long insertIgnoreConflictReturningId(@Param("alert") AlertEntity alert);

    /** 唯一冲突后按稳定指纹读取已有告警 id；避免拉取整行 JSONB 字段，并强制刷新一级缓存。 */
    Long selectIdByFingerprint(@Param("fingerprint") String fingerprint);

    /**
     * 小批次合并更新重复告警次数与最近接收时间。
     * 数据库侧原子执行 {@code occurrence_count + delta} 与 {@code GREATEST(last_seen_at, ...)}，
     * 避免并发读改写丢失增量及时间回退。
     */
    int batchIncrementOccurrenceStats(@Param("deltas") List<AlertStatDelta> deltas);
}
