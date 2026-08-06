package com.opspilot.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.opspilot.knowledge.entity.KnowledgeDocumentVersionEntity;
import org.apache.ibatis.annotations.Mapper;

/** 文档版本的简单持久化走 MyBatis-Plus；后续任务领取等锁语义查询再使用 XML。 */
@Mapper
public interface KnowledgeDocumentVersionRepository extends BaseMapper<KnowledgeDocumentVersionEntity> {
}
