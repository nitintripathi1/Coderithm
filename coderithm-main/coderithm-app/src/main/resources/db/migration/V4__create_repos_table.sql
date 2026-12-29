-- =============================================================
-- V4: Create repos table
-- =============================================================

CREATE TABLE repos (
    id             UUID          PRIMARY KEY,
    owner_id       UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name           VARCHAR(150)  NOT NULL,
    github_url     VARCHAR(500)  NOT NULL,
    default_branch VARCHAR(100)  NOT NULL DEFAULT 'main',
    description    VARCHAR(1000),
    status         VARCHAR(32)   NOT NULL DEFAULT 'PENDING',
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_repos_owner_github_url UNIQUE (owner_id, github_url)
);

CREATE INDEX idx_repos_owner_id ON repos (owner_id);
