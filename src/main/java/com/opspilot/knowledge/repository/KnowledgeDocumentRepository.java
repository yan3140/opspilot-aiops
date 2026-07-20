package com.opspilot.knowledge.repository;

import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KnowledgeDocumentRepository extends BaseMapper<KnowledgeDocumentEntity> {

    default Optional<KnowledgeDocumentEntity> selectByContentHash(String contentHash) {
        return Optional.ofNullable(selectOne(
            new QueryWrapper<KnowledgeDocumentEntity>().eq("content_hash", contentHash)
        ));
    }
}
