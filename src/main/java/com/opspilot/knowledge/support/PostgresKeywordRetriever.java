package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.domain.KnowledgeBaseScope;
import com.opspilot.knowledge.core.port.KeywordRetriever;
import com.opspilot.knowledge.core.retrieval.ExactMatchType;
import com.opspilot.knowledge.core.retrieval.RetrievalCandidate;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * PostgreSQL pg_trgm 关键词 Adapter。它只处理当前发布且关键词索引就绪的版本，
 * 让向量暂不可用时仍能向诊断链路提供可追溯的精确证据。
 */
@Service
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
public class PostgresKeywordRetriever implements KeywordRetriever {

    private static final double MIN_SIMILARITY = 0.20D;
    private static final String SEARCH_SQL = """
        SELECT chunk.id,
               chunk.document_id::text AS document_id,
               chunk.document_version_id::text AS document_version_id,
               chunk.content,
               COALESCE(chunk.metadata ->> 'title', '') AS title,
               COALESCE(chunk.metadata ->> 'section', '') AS section,
               COALESCE(chunk.metadata ->> 'source', '') AS source,
               GREATEST(
                   similarity(chunk.content, :needle),
                   similarity(COALESCE(chunk.metadata ->> 'title', ''), :needle),
                   similarity(COALESCE(chunk.metadata ->> 'source', ''), :needle)
               ) AS keyword_score,
               (
                   chunk.content ILIKE :literalPattern ESCAPE '!'
                   OR COALESCE(chunk.metadata ->> 'title', '') ILIKE :literalPattern ESCAPE '!'
                   OR COALESCE(chunk.metadata ->> 'source', '') ILIKE :literalPattern ESCAPE '!'
               ) AS exact_match
          FROM knowledge_chunk chunk
          JOIN knowledge_document document
            ON document.id = chunk.document_id
           AND document.current_version_id = chunk.document_version_id
          JOIN knowledge_document_version version
            ON version.id = chunk.document_version_id
         WHERE chunk.document_id::text IN (:documentIds)
           AND version.status IN ('READY', 'PARTIAL_READY')
           AND version.keyword_availability = 'READY'
           AND (
               chunk.content ILIKE :literalPattern ESCAPE '!'
               OR COALESCE(chunk.metadata ->> 'title', '') ILIKE :literalPattern ESCAPE '!'
               OR COALESCE(chunk.metadata ->> 'source', '') ILIKE :literalPattern ESCAPE '!'
               OR (NOT :exactOnly AND GREATEST(
                   similarity(chunk.content, :needle),
                   similarity(COALESCE(chunk.metadata ->> 'title', ''), :needle),
                   similarity(COALESCE(chunk.metadata ->> 'source', ''), :needle)
               ) >= :minimumSimilarity)
           )
         ORDER BY exact_match DESC, keyword_score DESC, chunk.id
         LIMIT :candidateK
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final KnowledgeRetrievalMetrics metrics;

    public PostgresKeywordRetriever(
        NamedParameterJdbcTemplate jdbcTemplate,
        KnowledgeRetrievalMetrics metrics
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.metrics = metrics;
    }

    @Override
    public List<RetrievalCandidate> retrieve(RetrievalQuery query, KnowledgeBaseScope scope, int candidateK) {
        return metrics.record("keyword", () -> retrieveCandidates(query, scope, candidateK));
    }

    private List<RetrievalCandidate> retrieveCandidates(
        RetrievalQuery query,
        KnowledgeBaseScope scope,
        int candidateK
    ) {
        if (scope.documentIds().isEmpty()) {
            return List.of();
        }
        String needle = query.query().strip();
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("needle", needle)
            .addValue("literalPattern", "%" + needle.replace("!", "!!").replace("%", "!%")
                .replace("_", "!_") + "%")
            .addValue("exactOnly", query.requestedMode() == com.opspilot.knowledge.core.retrieval.RetrievalMode.EXACT)
            .addValue("documentIds", scope.documentIds())
            .addValue("minimumSimilarity", MIN_SIMILARITY)
            .addValue("candidateK", candidateK);
        List<KeywordRow> rows = jdbcTemplate.query(SEARCH_SQL, parameters, new KeywordRowMapper());
        ExactMatchType exactType = exactType(needle);
        return java.util.stream.IntStream.range(0, rows.size())
            .mapToObj(index -> rows.get(index).toCandidate(index + 1, exactType))
            .toList();
    }

    private ExactMatchType exactType(String text) {
        String normalized = text.toUpperCase(Locale.ROOT);
        if (normalized.matches("[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+")) {
            return ExactMatchType.ERROR_CODE;
        }
        if (text.matches("[a-zA-Z_][a-zA-Z0-9_]*\\.[a-zA-Z0-9_.-]+")) {
            return ExactMatchType.CONFIG_KEY;
        }
        return ExactMatchType.IDENTIFIER;
    }

    private record KeywordRow(
        String chunkId,
        String documentId,
        String documentVersionId,
        String content,
        String title,
        String section,
        String source,
        double score,
        boolean exactMatch
    ) {
        private RetrievalCandidate toCandidate(int rank, ExactMatchType exactType) {
            return new RetrievalCandidate(
                chunkId,
                documentId,
                documentVersionId,
                content,
                title,
                section,
                source,
                rank,
                null,
                exactMatch,
                exactMatch ? exactType : null,
                null,
                score,
                null,
                score
            );
        }
    }

    private static final class KeywordRowMapper implements RowMapper<KeywordRow> {

        @Override
        public KeywordRow mapRow(ResultSet resultSet, int rowNum) throws SQLException {
            return new KeywordRow(
                resultSet.getString("id"),
                resultSet.getString("document_id"),
                resultSet.getString("document_version_id"),
                resultSet.getString("content"),
                resultSet.getString("title"),
                resultSet.getString("section"),
                resultSet.getString("source"),
                resultSet.getDouble("keyword_score"),
                resultSet.getBoolean("exact_match")
            );
        }
    }
}
