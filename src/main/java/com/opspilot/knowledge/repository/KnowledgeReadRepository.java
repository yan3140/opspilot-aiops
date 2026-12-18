package com.opspilot.knowledge.repository;

import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 在向量查询前解析当前可用版本，避免旧版本占据 TopK 或进入证据。 */
@Mapper
public interface KnowledgeReadRepository {
    List<String> selectVectorVersionIds(@Param("documentIds") Set<String> documentIds);
}
