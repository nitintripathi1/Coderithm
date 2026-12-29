-- =============================================================
-- V6: Create indexed_files and ingestion_skipped_files tables
-- Supports incremental indexing via file content hashes and
-- safe auditing of skipped files without storing secret values.
-- =============================================================

CREATE TABLE indexed_files (
    id           UUID          PRIMARY KEY,
    repo_id      UUID          NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    file_path    VARCHAR(1000) NOT NULL,
    language     VARCHAR(50)   NOT NULL,
    content_hash VARCHAR(64)   NOT NULL,
    commit_sha   VARCHAR(64)   NOT NULL,
    chunk_count  INTEGER       NOT NULL DEFAULT 0,
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_indexed_files_repo_path UNIQUE (repo_id, file_path)
);

CREATE INDEX idx_indexed_files_repo_id ON indexed_files (repo_id);

CREATE TABLE ingestion_skipped_files (
    id         UUID          PRIMARY KEY,
    job_id     UUID          NOT NULL REFERENCES ingestion_jobs (id) ON DELETE CASCADE,
    file_path  VARCHAR(1000) NOT NULL,
    reason     VARCHAR(64)   NOT NULL,
    category   VARCHAR(100),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_skipped_files_job_id ON ingestion_skipped_files (job_id);
