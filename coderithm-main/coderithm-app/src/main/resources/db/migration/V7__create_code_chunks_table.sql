-- =============================================================
-- V7: Create code_chunks table (plain text chunks only; Phase 2)
-- =============================================================

CREATE TABLE code_chunks (
    id           UUID          PRIMARY KEY,
    repo_id      UUID          NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    file_path    VARCHAR(1000) NOT NULL,
    language     VARCHAR(50)   NOT NULL,
    start_line   INTEGER       NOT NULL,
    end_line     INTEGER       NOT NULL,
    commit_sha   VARCHAR(64)   NOT NULL,
    content_hash VARCHAR(64)   NOT NULL,
    content      TEXT          NOT NULL,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_code_chunks_lines CHECK (start_line >= 1 AND end_line >= start_line)
);

CREATE INDEX idx_code_chunks_repo_id ON code_chunks (repo_id);
CREATE INDEX idx_code_chunks_repo_file ON code_chunks (repo_id, file_path);
CREATE INDEX idx_code_chunks_content_hash ON code_chunks (repo_id, content_hash);
