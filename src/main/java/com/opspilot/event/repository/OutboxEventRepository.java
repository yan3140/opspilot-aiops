package com.opspilot.event.repository;

import com.opspilot.event.entity.OutboxEventEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Outbox Mapper；普通写入使用 MyBatis-Plus，带行锁的领取查询由 XML 管理。 */
@Mapper
public interface OutboxEventRepository extends BaseMapper<OutboxEventEntity> {

    /** 多实例发布器用 SKIP LOCKED 并行领取，避免等待同一批事件。 */
    List<OutboxEventEntity> claimUnpublished(@Param("limit") int limit);
}
