package com.opspilot.knowledge.repository;

import com.opspilot.knowledge.entity.KnowledgeDocumentEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Set;
import java.util.Optional;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KnowledgeDocumentRepository extends BaseMapper<KnowledgeDocumentEntity> {

    default Optional<KnowledgeDocumentEntity> selectByContentHash(String contentHash) {
        return Optional.ofNullable(selectOne(
            new QueryWrapper<KnowledgeDocumentEntity>().eq("content_hash", contentHash)
        ));
    }

    /**
     * 向量库不能单独判断文档版本是否已经发布，必须由关系库给出可检索范围。
     * 当前实现只有一个全局知识库，后续多知识库和 ACL 接入时在此处扩展范围条件。
     */
    default Set<String> selectPublishedDocumentIds() {
        return selectList(new QueryWrapper<KnowledgeDocumentEntity>().isNotNull("current_version_id"))
            .stream()
            .map(document -> Long.toString(document.id()))
            .collect(Collectors.toUnmodifiableSet());
    }
}
