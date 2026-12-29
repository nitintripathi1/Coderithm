-- =============================================================
-- V8: Create chunk_embeddings table for 768-dim pgvector storage
-- Uses cosine similarity (vector_cosine_ops) with HNSW index,
-- JSONB metadata filtering, and explicit embedding model tracking.
-- =============================================================

CREATE TABLE chunk_embeddings (
    id                   UUID          PRIMARY KEY,
    chunk_id             UUID          NOT NULL REFERENCES code_chunks (id) ON DELETE CASCADE,
    repo_id              UUID          NOT NULL REFERENCES repos (id) ON DELETE CASCADE,
    file_path            VARCHAR(1000) NOT NULL,
    language             VARCHAR(50)   NOT NULL,
    start_line           INTEGER       NOT NULL,
    end_line             INTEGER       NOT NULL,
    commit_sha           VARCHAR(64)   NOT NULL,
    content_hash         VARCHAR(64)   NOT NULL,
    embedding_model      VARCHAR(100)  NOT NULL,
    embedding_dimensions INTEGER       NOT NULL DEFAULT 768,
    metadata             JSONB         NOT NULL DEFAULT '{}'::jsonb,
    embedding            vector(768)   NOT NULL,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_chunk_embeddings_chunk_id UNIQUE (chunk_id),
    CONSTRAINT chk_chunk_embeddings_dims CHECK (embedding_dimensions = 768)
);

CREATE INDEX idx_chunk_embeddings_repo_model
    ON chunk_embeddings (repo_id, embedding_model);

CREATE INDEX idx_chunk_embeddings_hash_model
    ON chunk_embeddings (content_hash, embedding_model);

CREATE INDEX idx_chunk_embeddings_metadata_gin
    ON chunk_embeddings USING gin (metadata);

CREATE INDEX idx_chunk_embeddings_hnsw
    ON chunk_embeddings USING hnsw (embedding vector_cosine_ops);
