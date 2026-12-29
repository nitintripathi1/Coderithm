-- =============================================================
-- V5: Create ingestion_jobs table
-- Tracks asynchronous repository ingestion and re-indexing jobs.
-- =============================================================

CREATE TABLE ingestion_jobs (
    id                     UUID          PRIMARY KEY,
    repo_id                UUID          NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    status                 VARCHAR(32)   NOT NULL,
    reindex                BOOLEAN       NOT NULL DEFAULT FALSE,
    commit_sha             VARCHAR(64),
    total_files_discovered INTEGER       NOT NULL DEFAULT 0,
    files_processed        INTEGER       NOT NULL DEFAULT 0,
    files_skipped          INTEGER       NOT NULL DEFAULT 0,
    chunks_created         INTEGER       NOT NULL DEFAULT 0,
    error_message          VARCHAR(1000),
    started_at             TIMESTAMPTZ,
    completed_at           TIMESTAMPTZ,
    created_at             TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ingestion_jobs_repo_created ON ingestion_jobs (repo_id, created_at DESC);

CREATE UNIQUE INDEX uk_ingestion_jobs_active_repo
    ON ingestion_jobs (repo_id)
    WHERE status IN ('QUEUED', 'RUNNING');
