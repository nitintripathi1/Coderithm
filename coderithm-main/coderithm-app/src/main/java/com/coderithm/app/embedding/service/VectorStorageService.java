package com.coderithm.app.embedding.service;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import com.coderithm.app.embedding.domain.VectorChunkMatch;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class VectorStorageService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final EmbeddingService embeddingService;

    public VectorStorageService(JdbcTemplate jdbcTemplate,
                                ObjectMapper objectMapper,
                                EmbeddingService embeddingService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.embeddingService = embeddingService;
    }

    @Transactional(readOnly = true)
    public void assertModelCompatibleForRepo(UUID repoId, String targetModel, boolean reindex) {
        if (reindex) {
            return;
        }
        List<String> existingModels = findDistinctModelsByRepoId(repoId);
        for (String existingModel : existingModels) {
            if (!targetModel.equals(existingModel)) {
                throw new IncompatibleEmbeddingModelException(
                        "Repository is indexed with embedding model '" + existingModel
                                + "', which is incompatible with configured model '" + targetModel
                                + "'. Run a full reindex to rebuild embeddings.");
            }
        }
    }

    @Transactional(readOnly = true)
    public List<String> findDistinctModelsByRepoId(UUID repoId) {
        return jdbcTemplate.queryForList(
                "SELECT DISTINCT embedding_model FROM chunk_embeddings WHERE repo_id = ?",
                String.class,
                repoId);
    }

    @Transactional(readOnly = true)
    public Map<String, float[]> findReusableEmbeddings(Collection<String> contentHashes, String embeddingModel) {
        if (contentHashes == null || contentHashes.isEmpty()) {
            return Map.of();
        }

        List<String> hashList = new ArrayList<>(contentHashes);
        String placeholders = String.join(",", Collections.nCopies(hashList.size(), "?"));
        String sql = """
                SELECT DISTINCT ON (content_hash) content_hash, embedding::text AS vec
                FROM chunk_embeddings
                WHERE embedding_model = ?
                  AND embedding_dimensions = ?
                  AND content_hash IN (%s)
                """.formatted(placeholders);

        List<Object> params = new ArrayList<>(hashList.size() + 2);
        params.add(embeddingModel);
        params.add(GeminiEmbeddingProperties.FIXED_DIMENSIONS);
        params.addAll(hashList);

        Map<String, float[]> reusable = new HashMap<>();
        jdbcTemplate.query(sql, rs -> {
            String hash = rs.getString("content_hash");
            String vecText = rs.getString("vec");
            reusable.put(hash, parseVectorLiteral(vecText));
        }, params.toArray());

        return reusable;
    }

    @Transactional
    public void storeChunkEmbeddings(List<ChunkEmbeddingRecord> records, String embeddingModel) {
        if (records == null || records.isEmpty()) {
            return;
        }

        String sql = """
                INSERT INTO chunk_embeddings (
                    id, chunk_id, repo_id, file_path, language,
                    start_line, end_line, commit_sha, content_hash,
                    embedding_model, embedding_dimensions, metadata, embedding, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS vector), ?)
                ON CONFLICT (chunk_id) DO NOTHING
                """;

        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.batchUpdate(sql, records, 100, (ps, item) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, item.chunkId());
            ps.setObject(3, item.repoId());
            ps.setString(4, item.filePath());
            ps.setString(5, item.language());
            ps.setInt(6, item.startLine());
            ps.setInt(7, item.endLine());
            ps.setString(8, item.commitSha());
            ps.setString(9, item.contentHash());
            ps.setString(10, embeddingModel);
            ps.setInt(11, GeminiEmbeddingProperties.FIXED_DIMENSIONS);
            ps.setString(12, serializeMetadata(buildMetadata(item, embeddingModel)));
            ps.setString(13, toVectorLiteral(item.embedding()));
            ps.setTimestamp(14, now);
        });
    }

    @Transactional
    public int deleteByRepoId(UUID repoId) {
        return jdbcTemplate.update("DELETE FROM chunk_embeddings WHERE repo_id = ?", repoId);
    }

    @Transactional(readOnly = true)
    public long countByRepoId(UUID repoId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chunk_embeddings WHERE repo_id = ?",
                Long.class,
                repoId);
        return count == null ? 0L : count;
    }

    @Transactional(readOnly = true)
    public List<VectorChunkMatch> similaritySearch(UUID repoId,
                                                   String queryText,
                                                   int topK,
                                                   Map<String, Object> metadataFilter) {
        return similaritySearch(repoId, queryText, topK, metadataFilter, null);
    }

    @Transactional(readOnly = true)
    public List<VectorChunkMatch> similaritySearch(UUID repoId,
                                                   String queryText,
                                                   int topK,
                                                   Map<String, Object> metadataFilter,
                                                   String filePathPrefix) {
        if (repoId == null) {
            throw new IllegalArgumentException("repoId is required for vector retrieval");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive");
        }

        String configuredModel = embeddingService.configuredModel();
        assertModelCompatibleForRepo(repoId, configuredModel, false);

        float[] queryVector = embeddingService.embedQuery(queryText);
        String vectorLiteral = toVectorLiteral(queryVector);

        StringBuilder sql = new StringBuilder("""
                SELECT ce.chunk_id,
                       ce.repo_id,
                       ce.file_path,
                       ce.language,
                       ce.start_line,
                       ce.end_line,
                       ce.commit_sha,
                       ce.content_hash,
                       ce.embedding_model,
                       (1 - (ce.embedding <=> CAST(? AS vector))) AS similarity,
                       cc.content,
                       ce.metadata::text AS metadata_json
                FROM chunk_embeddings ce
                JOIN code_chunks cc ON cc.id = ce.chunk_id
                WHERE ce.repo_id = ?
                  AND ce.embedding_model = ?
                """);

        List<Object> params = new ArrayList<>();
        params.add(vectorLiteral);
        params.add(repoId);
        params.add(configuredModel);

        if (metadataFilter != null && !metadataFilter.isEmpty()) {
            sql.append(" AND ce.metadata @> CAST(? AS jsonb)");
            params.add(serializeMetadata(metadataFilter));
        }

        if (filePathPrefix != null && !filePathPrefix.isBlank()) {
            sql.append(" AND ce.file_path LIKE ? ESCAPE '\\'");
            params.add(escapeLikePrefix(filePathPrefix.trim()) + "%");
        }

        sql.append(" ORDER BY ce.embedding <=> CAST(? AS vector) ASC LIMIT ?");
        params.add(vectorLiteral);
        params.add(topK);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> new VectorChunkMatch(
                rs.getObject("chunk_id", UUID.class),
                rs.getObject("repo_id", UUID.class),
                rs.getString("file_path"),
                rs.getString("language"),
                rs.getInt("start_line"),
                rs.getInt("end_line"),
                rs.getString("commit_sha"),
                rs.getString("content_hash"),
                rs.getString("embedding_model"),
                rs.getDouble("similarity"),
                rs.getString("content"),
                deserializeMetadata(rs.getString("metadata_json"))
        ), params.toArray());
    }

    private String escapeLikePrefix(String prefix) {
        return prefix
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private Map<String, Object> buildMetadata(ChunkEmbeddingRecord item, String embeddingModel) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("repo_id", item.repoId().toString());
        metadata.put("chunk_id", item.chunkId().toString());
        metadata.put("file_path", item.filePath());
        metadata.put("language", item.language());
        metadata.put("start_line", item.startLine());
        metadata.put("end_line", item.endLine());
        metadata.put("commit_sha", item.commitSha());
        metadata.put("content_hash", item.contentHash());
        metadata.put("embedding_model", embeddingModel);
        return metadata;
    }

    private String serializeMetadata(Map<String, Object> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize chunk embedding metadata", ex);
        }
    }

    private Map<String, Object> deserializeMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize chunk embedding metadata", ex);
        }
    }

    static String toVectorLiteral(float[] vector) {
        if (vector == null || vector.length != GeminiEmbeddingProperties.FIXED_DIMENSIONS) {
            int len = vector == null ? 0 : vector.length;
            throw new EmbeddingException(
                    "Vector must have exactly " + GeminiEmbeddingProperties.FIXED_DIMENSIONS + " dimensions, got " + len);
        }
        StringBuilder sb = new StringBuilder(vector.length * 10);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            float v = vector[i];
            if (!Float.isFinite(v)) {
                throw new EmbeddingException("Embedding vector contains non-finite value at index " + i);
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v);
        }
        sb.append(']');
        return sb.toString();
    }

    static float[] parseVectorLiteral(String literal) {
        if (literal == null || literal.length() < 2) {
            throw new EmbeddingException("Invalid pgvector text representation");
        }
        String trimmed = literal.trim();
        if (trimmed.startsWith("[")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("]")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String[] parts = trimmed.split(",");
        if (parts.length != GeminiEmbeddingProperties.FIXED_DIMENSIONS) {
            throw new EmbeddingException(
                    "Stored pgvector dimension mismatch: expected "
                            + GeminiEmbeddingProperties.FIXED_DIMENSIONS + ", got " + parts.length);
        }
        float[] values = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            values[i] = Float.parseFloat(parts[i].trim());
        }
        return values;
    }

    public record ChunkEmbeddingRecord(
            UUID chunkId,
            UUID repoId,
            String filePath,
            String language,
            int startLine,
            int endLine,
            String commitSha,
            String contentHash,
            float[] embedding
    ) {
    }
}
