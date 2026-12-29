-- =============================================================
-- V3: Create refresh_tokens table
-- Stores SHA-256 hashes of refresh tokens for rotation & revocation.
-- =============================================================

CREATE TABLE refresh_tokens (
    id                   UUID        PRIMARY KEY,
    user_id              UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash           VARCHAR(64) NOT NULL,
    family_id            UUID        NOT NULL,
    expires_at           TIMESTAMPTZ NOT NULL,
    revoked              BOOLEAN     NOT NULL DEFAULT FALSE,
    revoked_at           TIMESTAMPTZ,
    replaced_by_token_id UUID        REFERENCES refresh_tokens (id) ON DELETE SET NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash)
);

CREATE INDEX idx_refresh_tokens_user_id ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_family_id ON refresh_tokens (family_id);
