-- =============================================================
-- PostgreSQL initialization script for Coderithm
-- Runs on first container creation only
-- =============================================================

-- Enable pgvector extension for semantic search
CREATE EXTENSION IF NOT EXISTS vector;

-- Create dedicated read-only role for MCP SQL tools if absent
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'coderithm_readonly') THEN
        CREATE ROLE coderithm_readonly LOGIN PASSWORD 'coderithm_readonly';
    END IF;
    ALTER ROLE coderithm_readonly SET default_transaction_read_only = on;
END $$;
