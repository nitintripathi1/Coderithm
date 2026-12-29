# Coderithm RAG Retrieval Evaluation Report

- **Generated At**: `2026-11-28T15:36:25.038605800Z`
- **Golden Dataset Size**: 36 codebase questions across `auth`, `repo`, `ingestion`, `embedding`, `rag`, `streaming_redis`, `mcp_agent`, and `config_db`
- **Top-K Cutoff**: `K = 5`
- **Execution Environment**: Real PostgreSQL 16 (`pgvector` HNSW cosine similarity + `tsvector` GIN full-text & exact identifier search) via Testcontainers
- **Embedding Backend Note**: Measured using `DeterministicTestEmbeddingModel` (768-dimensional trigram/token projection) for reproducible offline benchmarking without external API variance.

## 1. Retrieval Strategy Comparison (Chunk Size = 80 lines, No File-Path Headers)

| Experiment | Strategy | Chunk Lines | File Headers | Indexed Chunks | Hit@1 | Hit@5 | MRR@5 | Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query | Total Tokens |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vector-Only Baseline | `VECTOR_ONLY` | 80 | No | 90 | 27.8% | 91.7% | 0.4856 | 84.0% | 31.76 | 2011.9 | 72430 |
| Hybrid + RRF | `HYBRID_RRF` | 80 | No | 90 | 38.9% | 97.2% | 0.6375 | 93.1% | 41.31 | 2041.3 | 73486 |
| Hybrid + Reranking | `HYBRID_RERANK` | 80 | No | 90 | 41.7% | 100.0% | 0.6491 | 97.9% | 35.56 | 1995.7 | 71845 |

## 2. Chunk Size Comparison (Hybrid RRF & Hybrid Rerank, No File-Path Headers)

| Experiment | Strategy | Chunk Lines | File Headers | Indexed Chunks | Hit@1 | Hit@5 | MRR@5 | Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query | Total Tokens |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Chunk Size 40L (RRF) | `HYBRID_RRF` | 40 | No | 91 | 38.9% | 97.2% | 0.6190 | 92.4% | 30.88 | 1717.9 | 61844 |
| Hybrid + RRF | `HYBRID_RRF` | 80 | No | 90 | 38.9% | 97.2% | 0.6375 | 93.1% | 41.31 | 2041.3 | 73486 |
| Chunk Size 120L (RRF) | `HYBRID_RRF` | 120 | No | 89 | 47.2% | 97.2% | 0.7083 | 93.8% | 22.22 | 1846.6 | 66476 |
| Chunk Size 40L (Rerank) | `HYBRID_RERANK` | 40 | No | 91 | 47.2% | 97.2% | 0.6759 | 93.8% | 30.24 | 1690.0 | 60841 |
| Hybrid + Reranking | `HYBRID_RERANK` | 80 | No | 90 | 41.7% | 100.0% | 0.6491 | 97.9% | 35.56 | 1995.7 | 71845 |
| Chunk Size 120L (Rerank) | `HYBRID_RERANK` | 120 | No | 89 | 36.1% | 100.0% | 0.6722 | 99.3% | 17.54 | 1829.9 | 65876 |

## 3. File-Path Header Comparison (Chunk Size = 80 lines)

| Experiment | Strategy | Chunk Lines | File Headers | Indexed Chunks | Hit@1 | Hit@5 | MRR@5 | Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query | Total Tokens |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vector-Only Baseline | `VECTOR_ONLY` | 80 | No | 90 | 27.8% | 91.7% | 0.4856 | 84.0% | 31.76 | 2011.9 | 72430 |
| Vector-Only + File Headers | `VECTOR_ONLY` | 80 | Yes | 90 | 33.3% | 94.4% | 0.5440 | 87.5% | 13.85 | 2055.6 | 74003 |
| Hybrid + RRF | `HYBRID_RRF` | 80 | No | 90 | 38.9% | 97.2% | 0.6375 | 93.1% | 41.31 | 2041.3 | 73486 |
| Hybrid + RRF + File Headers | `HYBRID_RRF` | 80 | Yes | 90 | 47.2% | 100.0% | 0.6944 | 93.1% | 16.63 | 2009.6 | 72345 |
| Hybrid + Reranking | `HYBRID_RERANK` | 80 | No | 90 | 41.7% | 100.0% | 0.6491 | 97.9% | 35.56 | 1995.7 | 71845 |
| Hybrid + Rerank + File Headers | `HYBRID_RERANK` | 80 | Yes | 90 | 41.7% | 100.0% | 0.6481 | 97.2% | 13.03 | 1997.4 | 71905 |

## 4. Per-Category Breakdown (Hybrid + Reranking)

| Category | Questions | Hit@5 | MRR@5 | Avg Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query |
|---|---:|---:|---:|---:|---:|---:|
| `auth` | 6 | 100.0% | 0.8889 | 100.0% | 33.58 | 1935.0 |
| `repo` | 3 | 100.0% | 0.6111 | 100.0% | 38.07 | 2043.3 |
| `ingestion` | 6 | 100.0% | 0.4722 | 95.8% | 36.21 | 2103.2 |
| `embedding` | 3 | 100.0% | 0.5556 | 100.0% | 32.99 | 2132.0 |
| `rag` | 5 | 100.0% | 0.5333 | 95.0% | 32.11 | 1971.0 |
| `streaming_redis` | 4 | 100.0% | 0.3833 | 100.0% | 34.18 | 2059.8 |
| `mcp_agent` | 5 | 100.0% | 0.9000 | 95.0% | 30.77 | 1753.6 |
| `config_db` | 4 | 100.0% | 0.7500 | 100.0% | 49.25 | 2057.0 |
