-- =============================================================
-- V11: Human-in-the-loop pending actions, tool audit logs, and
-- PostgreSQL read-only role for MCP SQL tools.
-- =============================================================

CREATE TABLE pending_actions (
    id              UUID         PRIMARY KEY,
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    repo_id         UUID         NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    conversation_id UUID         REFERENCES conversations (id) ON DELETE SET NULL,
    tool_name       VARCHAR(100) NOT NULL,
    arguments_json  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    reason          TEXT         NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    result_json     JSONB,
    error_message   TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    reviewed_at     TIMESTAMPTZ,
    executed_at     TIMESTAMPTZ,
    CONSTRAINT chk_pending_actions_status
        CHECK (status IN ('PENDING', 'CONFIRMED', 'REJECTED', 'EXECUTED', 'FAILED'))
);

CREATE INDEX idx_pending_actions_user_repo_created
    ON pending_actions (user_id, repo_id, created_at DESC);

CREATE TABLE tool_audit_logs (
    id                UUID         PRIMARY KEY,
    user_id           UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    repo_id           UUID         NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    pending_action_id UUID         REFERENCES pending_actions (id) ON DELETE SET NULL,
    tool_name         VARCHAR(100) NOT NULL,
    action_type       VARCHAR(20)  NOT NULL,
    arguments_json    JSONB        NOT NULL DEFAULT '{}'::jsonb,
    outcome           VARCHAR(20)  NOT NULL,
    result_summary    TEXT,
    error_message     TEXT,
    duration_ms       BIGINT       NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_tool_audit_logs_type CHECK (action_type IN ('READ', 'WRITE', 'REJECTED')),
    CONSTRAINT chk_tool_audit_logs_outcome CHECK (outcome IN ('SUCCESS', 'FAILED', 'REJECTED'))
);

CREATE INDEX idx_tool_audit_logs_user_repo_created
    ON tool_audit_logs (user_id, repo_id, created_at DESC);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'coderithm_readonly') THEN
        CREATE ROLE coderithm_readonly LOGIN PASSWORD 'coderithm_readonly';
    END IF;
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO coderithm_readonly', current_database());
    GRANT USAGE ON SCHEMA public TO coderithm_readonly;
    GRANT SELECT ON TABLE repos, indexed_files, code_chunks, chunk_embeddings, ingestion_jobs, conversations, messages
        TO coderithm_readonly;
    REVOKE ALL ON TABLE users, refresh_tokens, pending_actions, tool_audit_logs FROM coderithm_readonly;
    ALTER ROLE coderithm_readonly SET default_transaction_read_only = on;
END $$;
