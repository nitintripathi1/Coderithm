-- =============================================================
-- V1: Enable pgvector extension
-- Coderithm uses pgvector for semantic search over code embeddings.
-- Embedding dimension: 768 (Gemini Embeddings API)
-- =============================================================

CREATE EXTENSION IF NOT EXISTS vector;
