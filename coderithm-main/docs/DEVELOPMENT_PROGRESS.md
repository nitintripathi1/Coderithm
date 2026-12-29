# Coderithm Development Progress

## Phase 0 — Development Environment & Infrastructure (Completed)
- Initialized Maven multi-module project (`coderithm-app` on `:8080`, `coderithm-mcp-server` on `:8081`) using Java 21, Spring Boot `3.4.1`, and Spring AI BOM `1.0.0`.
- Configured Docker Compose with `pgvector/pgvector:pg16` and `redis:7-alpine`.
- Enabled Actuator health endpoints and Flyway migration `V1__enable_pgvector.sql`.

## Phase 1 — Authentication & Repository Management (Completed)
- **Migrations**: `V2__create_users_table.sql`, `V3__create_refresh_tokens_table.sql`, `V4__create_repos_table.sql`.
- **Auth & Security**: User registration, login, BCrypt hashing, HS256 JWT access tokens (`jjwt 0.12.6`), SHA-256 hashed refresh tokens with one-time rotation and family-wide reuse revocation, stateless Spring Security filter chain, and centralized `GlobalExceptionHandler`.
- **Repositories**: `POST /api/repos`, `GET /api/repos`, `GET /api/repos/{id}`, `DELETE /api/repos/{id}` with DTO validation and strict service-layer ownership checks.

## Phase 2 — Repository Ingestion Engine (Completed)
- **Migrations**:
  - `V5__create_ingestion_jobs_table.sql` — job tracking (`QUEUED`, `RUNNING`, `COMPLETED`, `FAILED`) plus partial unique index `uk_ingestion_jobs_active_repo` preventing concurrent duplicate jobs per repository.
  - `V6__create_indexed_files_and_skipped_files_tables.sql` — file content hashes for incremental indexing and safe metadata records for skipped files.
  - `V7__create_code_chunks_table.sql` — plain-text code chunks with file path, language, 1-based `start_line` / `end_line`, `commit_sha`, `content_hash`, and `content`.
- **Capabilities Implemented**:
  - Public GitHub HTTPS-only cloning via JGit (`depth=1` shallow clone on HTTPS, branch validation, commit SHA capture, submodule disablement, configurable timeout and size limits, guaranteed temporary workspace cleanup).
  - SSRF protection (`GitUrlValidator`) rejecting non-HTTPS schemes, credentials in URLs, unexpected hosts/ports, query/fragment components, and traversal segments.
  - Safe file discovery (`FileDiscoveryService`) avoiding symlinks, enforcing file count/size limits, excluding build/dependency directories (`.git`, `node_modules`, `target`, `build`, `dist`, `.gradle`, `vendor`, etc.), filtering binary/asset/generated files, and validating UTF-8 text.
  - Heuristic secret detection (`SecretDetectionService`) scanning for private keys, cloud/API tokens, database credential URIs, JWTs, and hardcoded secret assignments without logging or persisting secret values.
  - Dedicated chunking engine (`ChunkingService`) with Java logical-block chunking, Markdown heading-aware chunking (respecting fenced code blocks), and configurable sliding-window fallback preserving exact 1-based line numbers and SHA-256 content hashes.
  - Bounded `ThreadPoolTaskExecutor` (`coderithm.ingestion.executor-*`) rejecting excess concurrency cleanly with `503 Service Unavailable`.
  - Transactional incremental indexing and full re-indexing (`IngestionPersistenceService`), keeping prior chunks intact if an ingestion fails.
- **API Endpoints**:
  - `POST /api/repos/{id}/ingest` (`202 Accepted`)
  - `GET /api/repos/{id}/status` (`200 OK`)
  - `POST /api/repos/{id}/reindex` (`202 Accepted`)
- **Known Limitations**:
  - Public GitHub repositories only (no private repo tokens/SSH auth yet).
  - Regex-based secret scanning is heuristic and cannot guarantee detection of all possible secrets.
  - Plain-text chunks only; embeddings and `pgvector` semantic indexing are deferred to Phase 3.
  - Ingestion job queue is in-memory (`ThreadPoolTaskExecutor`), so queued/running jobs do not survive an application restart.

## Phase 3 — Embedding & Vector Storage (Completed)
- **Migration**:
  - `V8__create_chunk_embeddings_table.sql` — `chunk_embeddings` table with `vector(768)`, `embedding_model`, `embedding_dimensions = 768` check constraint, JSONB `metadata` + GIN index, `(repo_id, embedding_model)` and `(content_hash, embedding_model)` indexes, and `HNSW` cosine similarity index (`vector_cosine_ops`).
- **Capabilities Implemented**:
  - Spring AI `EmbeddingModel` implementation (`GeminiEmbeddingModel`) calling Gemini `batchEmbedContents` with `x-goog-api-key` header, fixed `768` output dimensionality, batching (`16`–`32` documents), configurable HTTP connect/read timeouts, and exponential backoff on transient failures (`429`, `5xx`, network timeouts).
  - Independent embedding provider configuration (`coderithm.ai.embedding.*`) decoupled from chat completion (Phase 4).
  - Content-hash-based embedding reuse across duplicate chunks and incremental indexing runs (scoped by `embedding_model`).
  - Explicit embedding model compatibility enforcement (`IncompatibleEmbeddingModelException`) preventing silent mixing of incompatible models during incremental ingestion or vector retrieval.
  - Repository vector deletion (both service-level `deleteByRepoId` and `ON DELETE CASCADE` on repository/chunk deletion).
  - Cosine similarity vector retrieval (`VectorStorageService.similaritySearch`) with strict `repo_id` isolation and JSONB metadata filtering.
- **Known Limitations**:
  - Chat completion / RAG answer generation is deferred to Phase 4.
  - Gemini live API calls require setting `GEMINI_API_KEY` in the runtime environment.

## Phase 4 — RAG and Hybrid Retrieval (Completed)
- **Migration**:
  - `V9__add_chunk_fts_and_rag_tables.sql` — stored generated `tsvector` column `search_vector` + GIN index on `code_chunks` (weighted across file path segments `'A'`, camelCase-split identifiers `'B'`, and full chunk text `'C'`), `chat_conversations` table, and `chat_messages` table with `citations_json` JSONB.
- **Hybrid Retrieval**:
  - Vector similarity search (`VectorStorageService.similaritySearch`, Top 20 configurable via `coderithm.rag.retrieval.vector-top-k`) with `repo_id`, embedding-model compatibility check, `language` metadata filtering, and `file_path` prefix filtering.
  - PostgreSQL full-text keyword search (`KeywordSearchService`, Top 20 configurable via `coderithm.rag.retrieval.keyword-top-k`) combining `ts_rank_cd` on `search_vector` with case-sensitive and case-insensitive exact identifier and file-path matching (`repo_id` scoped).
  - Reciprocal Rank Fusion (`HybridRetrievalService.mergeWithRrf`) merging candidates using `score(d) = Σ 1 / (60 + rank(d))` (`rrf-k = 60`) and returning the top 5 (`final-top-k = 5`) chunks with deterministic tie-breaking and strict repository ownership enforcement (`RepoService.getOwnedRepoEntity`).
- **Chat Integration & Grounded Citations**:
  - Groq chat provider configured independently from Gemini embeddings via Spring AI `OpenAiApi` + `OpenAiChatModel` + `ChatClient` (`ChatConfig`) with HTTP connect/read timeouts and exponential backoff retries (`GroqChatService`).
  - Grounded prompt construction (`RagPromptBuilder`) treating retrieved chunks inside `<retrieved_context>` as untrusted data, forwarding bounded multi-turn conversation history (`max-history-messages = 6`), and requiring explicit non-answer reporting when context is insufficient.
  - Citation resolution (`CitationResolver`) validating model-cited chunk UUIDs strictly against retrieved chunks for the owned repository and resolving `file_path`, `start_line`, `end_line`, and `commit_sha`, dropping fabricated IDs.
- **API Endpoints**:
  - `POST /api/repos/{id}/search` (`200 OK`)
  - `POST /api/repos/{id}/chat` (`200 OK`)
  - `GET /api/repos/{id}/conversations` (`200 OK`)
  - `GET /api/repos/{id}/conversations/{conversationId}` (`200 OK`)
- **Known Limitations**:
  - Live chat completion requires setting `GROQ_API_KEY` in the runtime environment.
  - MCP agent tool orchestration is deferred to the next phase.

## Phase 5 — Streaming, Redis Cache, Memory & Rate Limiting (Completed)
- **Migration**:
  - `V10__rename_rag_tables_to_conversations_and_messages.sql` — standardizes persistent RAG history tables to `conversations` and `messages` without altering prior migrations.
- **SSE Streaming (`POST /api/chat`)**:
  - `ChatController` exposes `POST /api/chat` (`text/event-stream`) emitting incremental `token` events followed by `citations` and `done`, or `error` on provider failure/timeout.
  - `StreamingResponseExtractor` buffers only trailing partial sentinel prefixes (`[[CODERITHM_CITATIONS]]...[[/CODERITHM_CITATIONS]]`) so citation metadata never leaks into streamed `token` events while still resolving exact retrieved `chunk_id` citations after generation completes.
- **Redis Exact Cache, Conversation Memory & Bucket4j Rate Limiting**:
  - `RagCacheService` caches grounded answers under `hash(repo_id + normalized_question)` with configurable TTL (`coderithm.rag.cache.ttl-seconds`), and `RagCacheInvalidationListener` (`@TransactionalEventListener(AFTER_COMMIT)`) evicts all cache entries for a repository after ingestion/re-indexing or repository deletion.
  - `RedisConversationMemoryService` maintains bounded short-term memory scoped by `(user_id, repo_id, conversation_id)` with configurable TTL and transparently falls back to PostgreSQL `messages` on cache miss.
  - `RateLimitConfig` + `RateLimitService` integrate Bucket4j `8.14.0` (`LettuceBasedProxyManager`) backed by Redis for per-user rate limiting, returning HTTP `429 Too Many Requests` with `Retry-After` on exhaustion.
- **Known Limitations**:
  - Semantic caching and MCP agent tool orchestration are deferred to subsequent phases.

## Phase 6 — MCP Server & Agent Integration (Completed)
- **Migration & Read-Only DB Role**:
  - `V11__create_mcp_agent_tables_and_readonly_role.sql` — creates `pending_actions` and `tool_audit_logs` tables plus dedicated `coderithm_readonly` PostgreSQL login role (`default_transaction_read_only = on`) granted `SELECT` only on repository/RAG metadata tables (`repos`, `indexed_files`, `code_chunks`, `chunk_embeddings`, `ingestion_jobs`, `conversations`, `messages`) and denied access to `users`, `refresh_tokens`, `pending_actions`, and `tool_audit_logs`.
- **MCP Server (`coderithm-mcp-server`)**:
  - Spring AI WebMVC SSE MCP Server (`spring-ai-starter-mcp-server-webmvc`) exposing 6 `@Tool` endpoints via `MethodToolCallbackProvider`:
    - Read tools: `list_open_prs(repo)`, `get_pr_summary(repo, number)`, `search_issues(repo, query)`, `repo_stats(repoId)`, `run_readonly_sql(query)`.
    - Write tool: `create_issue(repo, title, body)`.
  - `ReadOnlySqlValidator` + `DatabaseMcpService` reject non-SELECT/comment/multi-statement/sensitive-table queries and enforce bounded `LIMIT` and `SET LOCAL statement_timeout` under `coderithm_readonly`.
- **MCP Client, Agent Router & Human-in-the-Loop (`coderithm-app`)**:
  - `McpClientService` connects over MCP SSE (`McpSyncClient` / `HttpClientSseClientTransport`), discovers tools dynamically, registers guarded read tools via `SyncMcpToolCallback` with Spring AI `ChatClient`, and handles connection/tool failures cleanly as `502 Bad Gateway` with automatic reconnect recovery.
  - `AgentIntentRouter` classifies requests into `QUESTION` (RAG), `ACTION` (MCP Agent), or `BOTH` (RAG + MCP Agent).
  - `McpToolPolicy` enforces tool allow-listing, argument validation, and repository ownership scoping (`repoId` + `owner/name`), while blocking unrequested write proposals from untrusted retrieved content.
  - `PendingActionService` & `ToolAuditService` enforce mandatory human confirmation before executing write tools (`create_issue`), supporting reviewable pending actions, confirmation, rejection, conflict protection (`409`), and persistent PostgreSQL audit logs.
- **API Endpoints**:
  - `POST /api/agent`, `GET /api/agent/tools`, `GET /api/agent/actions`, `GET /api/agent/actions/{actionId}`, `POST /api/agent/actions/{actionId}/confirm`, `POST /api/agent/actions/{actionId}/reject`, `GET /api/agent/audit-logs`.

## Phase 7 — Application Security Review & Hardening (Completed)
- **Prompt Injection Defense (`PromptInjectionGuard`)**:
  - Rejects direct instruction-override and delimiter-smuggling attacks (`</retrieved_context>`, `</chunk>`, `[[CODERITHM_CITATIONS]]`, control tokens) on `/api/repos/{id}/chat`, `/api/chat`, and `/api/agent`.
  - Sanitizes indirect prompt-injection payloads and boundary tags inside retrieved code chunks (`RagPromptBuilder`, `AgentOrchestrationService`) and external MCP tool outputs (`McpClientService`, `McpOutputSanitizer`).
- **Secret, PII & Output Sanitization (`SensitiveDataSanitizer`, `McpOutputSanitizer`, `SecretDetectionService`)**:
  - Masks API keys (`gh*`, `gsk_`, `AIza`, `AKIA`/`ASIA`, `sk-*`, `sk-ant-*`, `SG.*`, `hf_*`, `xox*`), Bearer headers, JWTs, PEM blocks, database credential URIs, emails, phone numbers, US SSNs, Luhn-verified cards, control characters, and `<script>` / `javascript:` / inline event handlers across RAG answers, SSE streams, search chunk previews, MCP tool responses, error responses, and tool audit logs (`ToolAuditService`).
  - Expanded ingestion secret detection for Anthropic, SendGrid, HuggingFace, and Bearer headers.
- **SSRF & Input Validation (`GitUrlValidator`, `RepoService`, `CreateRepoRequest`, `JGitRepositoryCloner`, DTOs)**:
  - Rejects dot-segments (`..`, `.`), backslash/percent-encoded traversal, unsafe branch names, non-HTTPS/non-`github.com` URLs, and DNS resolution to loopback, link-local metadata (`169.254.169.254`), RFC1918 private, CGNAT, or ULA addresses.
- **SQL Query Validation (`ReadOnlySqlValidator`, `McpToolPolicy`, `DatabaseMcpService`)**:
  - Blocks quoted identifier bypasses (`"users"`), system catalogs (`pg_catalog`, `information_schema`, `pg_stat_activity`), row locking (`FOR UPDATE`, `FOR SHARE`), dollar-quoting (`$$`), unicode/hex escapes, admin functions (`current_setting`, `set_config`, `pg_terminate_backend`, `query_to_xml`), and bounds `statement_timeout`.
- **JWT, Headers, Rate Limiting, Size Limits & Error/Logging Hardening**:
  - Rejects placeholder or low-entropy JWT signing secrets (`JwtService`), oversized Bearer tokens (`JwtAuthenticationFilter`), and invalid refresh token lengths (`RefreshTokenRequest`).
  - Enforces `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Cache-Control: no-store`, `Referrer-Policy: no-referrer`, and `Permissions-Policy` (`SecurityConfig`).
  - Extends Bucket4j + Redis rate limiting (`RateLimitService`) to `/api/auth/register|login|refresh`, `/api/repos/{id}/search`, and `/api/repos/{id}/ingest|reindex`.
  - Enforces bounded HTTP request payloads (`RequestSizeLimitFilter` `413 Payload Too Large` + Tomcat/header/multipart limits) and consistent sanitized exception/dev-logging behavior (`GlobalExceptionHandler`, `application-dev.yml`).

## Phase 8 — Evaluation Harness & Observability (Completed)
- **RAG Evaluation Harness**:
  - Created a `36`-question golden codebase evaluation dataset (`eval/golden-dataset.json`) with realistic sample corpus (`SampleCorpusBuilder`) and reproducible PostgreSQL benchmark runner (`RetrievalEvaluationHarness` / `RetrievalEvaluationHarnessTest`).
  - Added deterministic second-stage lexical + path + symbol + dual-signal reranker (`RetrievalReranker`) and optional file-path header prepending in `ChunkingService`.
  - Measured Hit@1, Hit@5, Mean Reciprocal Rank (MRR@5), keyword coverage, average retrieval latency, and token consumption across vector-only retrieval, hybrid RRF, hybrid + reranking, chunk sizes (`40`/`80`/`120` lines), and file-path headers, generating `docs/EVALUATION_REPORT.md` directly from measured outputs.
- **Observability (Actuator, Micrometer, Prometheus & Grafana)**:
  - Enabled `micrometer-registry-prometheus` and `/actuator/prometheus` on both `coderithm-app` and `coderithm-mcp-server`.
  - Added `CoderithmMetrics` instrumenting request latency histograms, retrieval latency, LLM latency, embedding latency, token consumption, cache hits/misses & hit ratio gauge, ingestion completions & failures, MCP tool executions & latency, and Redis rate-limit rejections.
  - Added optional Docker Compose `monitoring` profile (`prometheus` on `:9090`, `grafana` on `:3000`) with Prometheus scrape configuration and auto-provisioned Grafana dashboard (`monitoring/grafana/dashboards/coderithm-observability.json`).

## Phase 9: Frontend and Final Integration (Completed)
- **Backend Phase 9 Support**:
  - Added `DebugMetrics` (`retrievalStrategy`, `cacheHit`, `latencyMs`, `promptTokens`, `completionTokens`, `totalTokens`) and `retrievedChunks` metadata to `RagChatResponse`, `AgentResponse`, and SSE `citations` / `done` events.
  - Added `GET /api/repos/{id}/chunks/{chunkId}` in `RagController` backed by `CodeChunkRepository.findByIdAndRepoId` with repository ownership enforcement for live code snippet previewing.
  - Enabled configurable CORS in `SecurityConfig` (`http://localhost:5173`, `http://localhost:3000`, `http://localhost`, and `127.0.0.1` equivalents).
- **Frontend (`coderithm-web/`)**:
  - Built React + Vite + Axios + React Router + Tailwind CSS SPA with consistent **Coderithm — Understand Your Code. Engineer Smarter.** branding.
  - Implemented Login/Register, Engineering Dashboard, Repository Management, Repository Indexing Progress (with skipped-file breakdown), AI Chat & Agent Workspace (SSE streaming, Markdown rendering, clickable citations, snippet preview modal, Human-in-the-Loop action confirmation cards, Developer Debug Panel), and persisted Conversation History.
- **Docker Compose Packaging & Verification**:
  - Added multi-stage Dockerfiles for `coderithm-mcp-server`, `coderithm-app`, and `coderithm-web` (Nginx SPA + unbuffered SSE proxy), updated `docker-compose.yml` & `.env.example`, verified end-to-end workflow via `FullWorkflowE2eIntegrationTest` and live UI screenshots (`docs/screenshots/01-login-register.png` .. `06-conversation-history.png`).
