package com.coderithm.mcp.service;

import com.coderithm.mcp.config.McpSqlProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DatabaseMcpService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate readOnlyTxTemplate;
    private final ReadOnlySqlValidator sqlValidator;
    private final McpSqlProperties sqlProperties;
    private final McpOutputSanitizer outputSanitizer;

    public DatabaseMcpService(JdbcTemplate jdbcTemplate,
                              PlatformTransactionManager transactionManager,
                              ReadOnlySqlValidator sqlValidator,
                              McpSqlProperties sqlProperties,
                              McpOutputSanitizer outputSanitizer) {
        this.jdbcTemplate = jdbcTemplate;
        this.readOnlyTxTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTxTemplate.setReadOnly(true);
        this.readOnlyTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.sqlValidator = sqlValidator;
        this.sqlProperties = sqlProperties;
        this.outputSanitizer = outputSanitizer;
    }

    public RepoStatsResult getRepoStats(UUID repoId) {
        if (repoId == null) {
            throw new IllegalArgumentException("repoId is required");
        }
        return readOnlyTxTemplate.execute(status -> {
            applyStatementTimeout();

            List<RepoMetaRow> repos = jdbcTemplate.query("""
                    SELECT id, name, github_url, default_branch, status
                    FROM repos
                    WHERE id = ?
                    """, (rs, rowNum) -> new RepoMetaRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("github_url"),
                    rs.getString("default_branch"),
                    rs.getString("status")
            ), repoId);

            if (repos.isEmpty()) {
                throw new IllegalArgumentException("Repository not found: " + repoId);
            }
            RepoMetaRow repo = repos.getFirst();

            Long indexedFiles = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM indexed_files WHERE repo_id = ?",
                    Long.class,
                    repoId);
            Long totalChunks = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM code_chunks WHERE repo_id = ?",
                    Long.class,
                    repoId);
            Long totalEmbeddings = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM chunk_embeddings WHERE repo_id = ?",
                    Long.class,
                    repoId);

            List<LatestJobRow> jobs = jdbcTemplate.query("""
                    SELECT status, commit_sha
                    FROM ingestion_jobs
                    WHERE repo_id = ?
                    ORDER BY created_at DESC
                    LIMIT 1
                    """, (rs, rowNum) -> new LatestJobRow(
                    rs.getString("status"),
                    rs.getString("commit_sha")
            ), repoId);

            String latestJobStatus = jobs.isEmpty() ? "NONE" : jobs.getFirst().status();
            String latestCommitSha = jobs.isEmpty() ? null : jobs.getFirst().commitSha();

            return new RepoStatsResult(
                    repo.id(),
                    repo.name(),
                    repo.githubUrl(),
                    repo.defaultBranch(),
                    repo.status(),
                    indexedFiles == null ? 0L : indexedFiles,
                    totalChunks == null ? 0L : totalChunks,
                    totalEmbeddings == null ? 0L : totalEmbeddings,
                    latestJobStatus,
                    latestCommitSha);
        });
    }

    public SqlQueryResult runReadOnlySql(String rawQuery) {
        ReadOnlySqlValidator.ValidatedQuery validated = sqlValidator.validateAndNormalize(
                rawQuery, sqlProperties.maxRows());

        return readOnlyTxTemplate.execute(status -> {
            applyStatementTimeout();
            jdbcTemplate.setMaxRows(validated.effectiveLimit());

            List<String> columns = new ArrayList<>();
            List<Map<String, Object>> rows = jdbcTemplate.query(validated.boundedSql(), rs -> {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                for (int i = 1; i <= colCount; i++) {
                    columns.add(meta.getColumnLabel(i));
                }
                List<Map<String, Object>> result = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>(colCount);
                    for (int i = 1; i <= colCount; i++) {
                        Object val = rs.getObject(i);
                        row.put(columns.get(i - 1), val != null ? val.toString() : null);
                    }
                    result.add(row);
                }
                return result;
            });

            List<Map<String, Object>> safeRows = rows == null ? List.of() : outputSanitizer.sanitizeSqlRows(rows);
            return new SqlQueryResult(columns, safeRows, safeRows.size(), validated.effectiveLimit());
        });
    }

    private void applyStatementTimeout() {
        int timeoutMs = Math.max(100, Math.min(sqlProperties.statementTimeoutMs(), 30_000));
        jdbcTemplate.execute("SET LOCAL statement_timeout = '" + timeoutMs + "'");
    }

    private record RepoMetaRow(UUID id, String name, String githubUrl, String defaultBranch, String status) {
    }

    private record LatestJobRow(String status, String commitSha) {
    }

    public record RepoStatsResult(
            UUID repoId,
            String name,
            String githubUrl,
            String defaultBranch,
            String status,
            long indexedFilesCount,
            long chunksCount,
            long embeddingsCount,
            String latestIngestionStatus,
            String latestCommitSha
    ) {
    }

    public record SqlQueryResult(
            List<String> columns,
            List<Map<String, Object>> rows,
            int rowCount,
            int maxRowsLimit
    ) {
    }
}
