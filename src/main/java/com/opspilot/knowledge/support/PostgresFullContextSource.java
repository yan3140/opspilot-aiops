package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.domain.KnowledgeChunk;
import com.opspilot.knowledge.core.port.FullContextSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** 读取当前已发布版本的完整分块，供小范围 runbook 在 Token 预算内直接作为上下文使用。 */
@Component
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class PostgresFullContextSource implements FullContextSource {

    private static final String LOAD_SQL = """
        SELECT chunk.id,
               chunk.document_id::text AS document_id,
               chunk.document_version_id::text AS document_version_id,
               chunk.chunk_index,
               chunk.content,
               COALESCE(chunk.metadata ->> 'title', '') AS title,
               COALESCE(chunk.metadata ->> 'section', '') AS section,
               COALESCE(chunk.metadata ->> 'source', '') AS source
          FROM knowledge_chunk chunk
          JOIN knowledge_document document
            ON document.id = chunk.document_id
           AND document.current_version_id = chunk.document_version_id
          JOIN knowledge_document_version version
            ON version.id = chunk.document_version_id
         WHERE chunk.document_id::text IN (:documentIds)
           AND version.status IN ('READY', 'PARTIAL_READY')
         ORDER BY chunk.document_id, chunk.chunk_index
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final KnowledgeRetrievalMetrics metrics;

    public PostgresFullContextSource(
        NamedParameterJdbcTemplate jdbcTemplate,
        KnowledgeRetrievalMetrics metrics
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.metrics = metrics;
    }

    @Override
    public List<KnowledgeChunk> load(KnowledgeBaseScope scope) {
        return metrics.record("full_context", () -> loadCurrentChunks(scope));
    }

    private List<KnowledgeChunk> loadCurrentChunks(KnowledgeBaseScope scope) {
        if (scope.documentIds().isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(
            LOAD_SQL,
            new MapSqlParameterSource("documentIds", scope.documentIds()),
            new KnowledgeChunkRowMapper()
        );
    }

    private static final class KnowledgeChunkRowMapper implements RowMapper<KnowledgeChunk> {

        @Override
        public KnowledgeChunk mapRow(ResultSet resultSet, int rowNum) throws SQLException {
            return new KnowledgeChunk(
                resultSet.getString("id"),
                resultSet.getString("document_id"),
                resultSet.getString("document_version_id"),
                resultSet.getInt("chunk_index"),
                resultSet.getString("content"),
                resultSet.getString("title"),
                resultSet.getString("section"),
                resultSet.getString("source"),
                Map.of()
            );
        }
    }
}
