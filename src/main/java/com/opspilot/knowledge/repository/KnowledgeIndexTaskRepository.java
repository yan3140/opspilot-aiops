package com.opspilot.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.opspilot.knowledge.entity.KnowledgeIndexTaskEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 普通任务写入走 BaseMapper，租约领取使用 XML 中的 PostgreSQL 行锁。 */
@Mapper
public interface KnowledgeIndexTaskRepository extends BaseMapper<KnowledgeIndexTaskEntity> {

    List<KnowledgeIndexTaskEntity> claimAvailable(@Param("limit") int limit);
}
