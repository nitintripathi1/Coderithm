-- =============================================================
-- V9: Add full-text search vector on code_chunks and RAG chat
-- conversation/message tables.
-- =============================================================

ALTER TABLE code_chunks
    ADD COLUMN search_vector tsvector
    GENERATED ALWAYS AS (
        setweight(to_tsvector('simple', coalesce(regexp_replace(file_path, '[/._-]+', ' ', 'g'), '')), 'A') ||
        setweight(to_tsvector('simple', coalesce(regexp_replace(content, '([a-z])([A-Z])', '\1 \2', 'g'), '')), 'B') ||
        setweight(to_tsvector('simple', coalesce(content, '')), 'C')
    ) STORED;

CREATE INDEX idx_code_chunks_search_vector
    ON code_chunks USING gin (search_vector);

CREATE TABLE chat_conversations (
    id         UUID         PRIMARY KEY,
    repo_id    UUID         NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    user_id    UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title      VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_chat_conversations_user_repo
    ON chat_conversations (user_id, repo_id, updated_at DESC);

CREATE TABLE chat_messages (
    id              UUID        PRIMARY KEY,
    conversation_id UUID        NOT NULL REFERENCES chat_conversations (id) ON DELETE CASCADE,
    role            VARCHAR(20) NOT NULL,
    content         TEXT        NOT NULL,
    citations_json  JSONB       NOT NULL DEFAULT '[]'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_chat_messages_role CHECK (role IN ('USER', 'ASSISTANT'))
);

CREATE INDEX idx_chat_messages_conversation_created
    ON chat_messages (conversation_id, created_at ASC);
