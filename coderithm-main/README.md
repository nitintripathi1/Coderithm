# Coderithm

> **Understand Your Code. Engineer Smarter.**

Coderithm is an AI-powered engineering assistant that understands codebases, analyzes technical documentation, answers questions with verifiable line-level citations, streams responses in real time, and orchestrates developer actions through Model Context Protocol (MCP) agents with Human-in-the-Loop approvals.

---

## Architecture

```
┌───────────────────────────────────────────────────────────┐
│                Coderithm Web (React + Vite)               │
│   Login · Dashboard · Repos · Indexing · SSE Chat · Logs  │
│                    :5173 (Nginx proxy)                    │
└─────────────────────────────┬─────────────────────────────┘
                              │ HTTP / SSE (/api/**)
┌─────────────────────────────▼─────────────────────────────┐
│                    Coderithm App (:8080)                  │
│   Auth/JWT · Ownership · JGit Ingestion · Hybrid RAG ·    │
│   SSE Streaming · Bucket4j Rate Limit · HITL MCP Agent    │
└───────────┬─────────────────┬─────────────────┬───────────┘
            │                 │                 │
   ┌────────▼────────┐ ┌──────▼──────┐ ┌────────▼────────────┐
   │   PostgreSQL    │ │    Redis    │ │ Coderithm MCP Server│
   │   + pgvector    │ │  Cache +    │ │ (WebMVC SSE :8081)  │
   │     :5432       │ │ Rate Limit  │ │ PRs · Issues · SQL  │
   └─────────────────┘ │   :6379     │ └─────────────────────┘
                       └─────────────┘

Optional monitoring profile (--profile monitoring):
   Prometheus (:9090) ──▶ scrapes /actuator/prometheus on :8080 & :8081
   Grafana    (:3000) ──▶ auto-provisioned "Coderithm Observability" dashboard
```

**Applications:**

| Service | Port | Purpose |
|---|---|---|
| `coderithm-web` | `5173` (`80` in container) | React + Vite + Tailwind UI + Nginx reverse proxy for `/api` (SSE unbuffered) and `/actuator` |
| `coderithm-app` | `8080` | Core backend — JWT auth, JGit ingestion, Gemini embeddings, pgvector + FTS hybrid RAG, SSE chat, HITL MCP agent |
| `coderithm-mcp-server` | `8081` | Spring AI MCP tool server — read-only GitHub PR/issue tools, read-only SQL queries, and guarded `create_issue` write tool |

**Infrastructure & Optional Monitoring:**

| Service | Image | Profile | Purpose |
|---|---|---|---|
| `postgres` | `pgvector/pgvector:pg16` | default | Relational persistence, FTS GIN index, and 768-d `pgvector` HNSW cosine search |
| `redis` | `redis:7-alpine` | default | Exact question caching, short-term conversation memory, and Bucket4j rate limiting |
| `prometheus` | `prom/prometheus:v3.2.1` | `monitoring` | Scrapes JVM, RAG, LLM, embedding, cache, ingestion, and MCP metrics |
| `grafana` | `grafana/grafana:11.5.2` | `monitoring` | Pre-provisioned dashboards for request latency, token usage, cache hit ratio, and tool executions |

---

## Technology Stack

- **Frontend:** React 19, Vite 6, React Router, Axios, Tailwind CSS, `react-markdown` (`remark-gfm`), `lucide-react`
- **Backend:** Java 21, Spring Boot 3.4, Spring AI 1.0, Spring Security + JJWT
- **Ingestion & Search:** JGit, PostgreSQL 16 + `pgvector` HNSW cosine similarity + `tsvector` GIN full-text search, Reciprocal Rank Fusion (`RRF`)
- **AI Providers:** Gemini Embeddings API (`gemini-embedding-001`, 768 dimensions) and Groq OpenAI-compatible Chat API (`openai/gpt-oss-120b` or configured chat model)
- **State, Streaming & Agents:** Server-Sent Events (`POST /api/chat`), Redis, Bucket4j, Spring AI MCP WebMVC Server/Client, Human-in-the-Loop `pending_actions` & `tool_audit_logs`
- **Packaging & Observability:** Flyway migrations (`V1`–`V11`), Spring Boot Actuator, Micrometer, Prometheus, Grafana, Docker Compose

---

## Prerequisites

- **Docker & Docker Compose** (recommended for full-stack startup)
- **Java 21+** and **Node.js 20+** (for local non-Docker development or running Maven tests)
- **Gemini API key** (`GEMINI_API_KEY`) for live 768-dimensional embeddings
- **Groq API key** (`GROQ_API_KEY`) for live RAG chat and agent completions
- **GitHub Token** (`GITHUB_TOKEN`, optional for public reads; required for `create_issue`)

---

## Quick Start (Docker Compose Full Stack)

### 1. Configure environment variables

```bash
cp .env.example .env
```

Edit `.env` and set at minimum:
- `JWT_SECRET`: A strong random secret of at least 32 characters (high entropy, no placeholder text)
- `GEMINI_API_KEY` and `GEMINI_EMBEDDING_MODEL=gemini-embedding-001`
- `GROQ_API_KEY` and `GROQ_CHAT_MODEL=openai/gpt-oss-120b`
- `GITHUB_TOKEN` (if executing `create_issue` via MCP)

### 2. Start all services

```bash
# Core full stack (PostgreSQL, Redis, MCP Server, Backend App, React UI)
docker compose up --build -d

# Or include Prometheus (:9090) and Grafana (:3000)
docker compose --profile monitoring up --build -d
```

### 3. Open Coderithm

- **Web UI:** `http://localhost:5173`
- **Backend Health:** `http://localhost:8080/actuator/health`
- **MCP Server Health:** `http://localhost:8081/actuator/health`
- **Grafana (with `monitoring` profile):** `http://localhost:3000` (default credentials: `admin` / `admin`)

---

## Local Development Setup

### 1. Start backing databases only

```bash
docker compose up -d postgres redis
```

### 2. Build and verify the Java modules

```bash
# Linux / macOS
./mvnw clean verify

# Windows (PowerShell / CMD)
.\mvnw.cmd clean verify
```

### 3. Run the MCP server and main backend

```bash
# Terminal 1 — MCP Tool Server (:8081)
./mvnw -pl coderithm-mcp-server spring-boot:run -Dspring-boot.run.profiles=dev

# Terminal 2 — Coderithm Backend (:8080)
./mvnw -pl coderithm-app spring-boot:run -Dspring-boot.run.profiles=dev
```

### 4. Run the React frontend (`:5173`)

```bash
cd coderithm-web
npm install
npm run dev
```

Vite dev/preview proxies `/api/*` and `/actuator/*` automatically to `http://localhost:8080`.

---

## Project Structure

```
coderithm/
├── coderithm-app/                        # Core Spring Boot backend (:8080)
│   ├── Dockerfile
│   └── src/main/
│       ├── java/com/coderithm/app/
│       │   ├── auth/                     # Registration, login, JWT, refresh rotation, CORS & SecurityConfig
│       │   ├── repo/                     # Repository CRUD & ownership enforcement
│       │   ├── ingestion/                # JGit cloning, SSRF URL check, secret scan, AST-aware chunking & jobs
│       │   ├── embedding/                # Gemini 768-d EmbeddingModel, batching, backoff, pgvector storage
│       │   ├── rag/                      # pgvector + PostgreSQL FTS + RRF, SSE /api/chat, Redis cache/memory/Bucket4j
│       │   ├── agent/                    # Intent router (QUESTION/ACTION/BOTH), MCP client, HITL pending actions & audits
│       │   ├── eval/                     # Golden dataset evaluation runner & metrics instrumentation
│       │   └── common/                   # Global exception handler, cache invalidation events, metrics, SHA-256 util
│       └── resources/db/migration/       # Flyway migrations V1..V11
├── coderithm-mcp-server/                 # Standalone Spring AI MCP tool server (:8081)
│   ├── Dockerfile
│   └── src/main/java/com/coderithm/mcp/
│       ├── config/                       # MCP WebMVC SSE config, GitHub & SQL properties
│       ├── service/                      # GitHubMcpClient, DatabaseMcpService, ReadOnlySqlValidator
│       └── tools/                        # list_open_prs, get_pr_summary, search_issues, repo_stats, run_readonly_sql, create_issue
├── coderithm-web/                        # React + Vite + Tailwind CSS SPA (:5173)
│   ├── Dockerfile
│   ├── nginx.conf                        # SPA fallback + unbuffered SSE proxy for /api/chat
│   └── src/
│       ├── api/                          # Axios instance w/ refresh-token retry, SSE streaming client, typed endpoints
│       ├── components/                   # AppLayout, MarkdownRenderer, CodeSnippetPreview, ActionConfirmationCard, DeveloperDebugPanel
│       ├── context/                      # AuthContext (JWT + refresh token lifecycle)
│       └── pages/                        # AuthPage, DashboardPage, RepositoriesPage, RepositoryIndexingPage, ChatPage, ConversationsPage
├── monitoring/                           # Prometheus scrape config & provisioned Grafana dashboard
├── docker/postgres/init.sql              # pgvector initialization
├── docs/
│   ├── EVALUATION_REPORT.md              # Full Phase 8 retrieval benchmark report
│   ├── DEVELOPMENT_PROGRESS.md           # Phase-by-phase engineering log
│   └── screenshots/                      # Verified live UI captures
├── docker-compose.yml                    # Full stack + optional monitoring profile
└── .env.example                          # Documented environment variable template
```

---

## API Documentation

### Authentication & Repositories

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register user with BCrypt hash and issue JWT access + refresh tokens |
| `POST` | `/api/auth/login` | Public | Authenticate user and issue JWT access + refresh tokens |
| `POST` | `/api/auth/refresh` | Public | Rotate refresh token hash in DB and issue a new JWT |
| `POST` | `/api/repos` | Bearer JWT | Register a public GitHub HTTPS URL (`owner/repo`) with SSRF validation |
| `GET` | `/api/repos` | Bearer JWT | List repositories owned by the authenticated user |
| `GET` | `/api/repos/{id}` | Bearer JWT | Get repository details (owner only) |
| `DELETE` | `/api/repos/{id}` | Bearer JWT | Delete repository, chunks, embeddings, and invalidate caches (owner only) |

### Repository Ingestion

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/repos/{id}/ingest` | Bearer JWT | Queue incremental ingestion from latest HEAD commit (`202 Accepted`) |
| `POST` | `/api/repos/{id}/reindex` | Bearer JWT | Queue full repository re-indexing (`202 Accepted`) |
| `GET` | `/api/repos/{id}/status` | Bearer JWT | Return latest job status, commit SHA, discovered/processed/skipped counts, and chunk count |

### Hybrid RAG, SSE Streaming & Snippet Inspection

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/chat` | Bearer JWT | Stream SSE events (`token`, `citations`, `done`, `error`) with exact cache, Redis memory & Bucket4j rate limit |
| `POST` | `/api/repos/{id}/search` | Bearer JWT | Execute hybrid pgvector + PostgreSQL FTS search fused via RRF (`score = Σ 1 / (60 + rank)`) |
| `POST` | `/api/repos/{id}/chat` | Bearer JWT | Blocking RAG chat response with citations, token usage, and latency debug metrics |
| `GET` | `/api/repos/{id}/chunks/{chunkId}` | Bearer JWT | Fetch sanitized source chunk text, language, file path, and line numbers for clickable citation preview |
| `GET` | `/api/repos/{id}/conversations` | Bearer JWT | List persisted PostgreSQL conversations owned by current user |
| `GET` | `/api/repos/{id}/conversations/{conversationId}` | Bearer JWT | Retrieve ordered messages and resolved citations for a conversation |

### MCP Agent & Human-in-the-Loop Approvals

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/agent` | Bearer JWT | Route prompt (`QUESTION` -> RAG, `ACTION` -> MCP Agent, `BOTH` -> RAG + MCP) with prompt-injection guards |
| `GET` | `/api/agent/tools` | Bearer JWT | Dynamically list allow-listed tools discovered from `coderithm-mcp-server` |
| `GET` | `/api/agent/actions` | Bearer JWT | List pending/confirmed/rejected Human-in-the-Loop write actions |
| `GET` | `/api/agent/actions/{actionId}` | Bearer JWT | Inspect pending action target arguments (owner only) |
| `POST` | `/api/agent/actions/{actionId}/confirm` | Bearer JWT | Confirm and execute pending write tool (`create_issue`), returning GitHub result and saving audit log |
| `POST` | `/api/agent/actions/{actionId}/reject` | Bearer JWT | Reject pending action without executing any write tool and record audit log |
| `GET` | `/api/agent/audit-logs` | Bearer JWT | List persisted MCP tool invocation audit logs owned by current user |
| `GET` | `/actuator/prometheus` | Public | Micrometer metrics scrape endpoint |

---

## RAG Evaluation Results

Evaluated against a **36-question golden dataset** across 8 categories (`auth`, `repo`, `ingestion`, `embedding`, `rag`, `streaming_redis`, `mcp_agent`, `config_db`) using PostgreSQL 16 (`pgvector` HNSW + `tsvector` GIN) and `DeterministicTestEmbeddingModel` (768 dimensions) at `K = 5`. Full results are recorded in [docs/EVALUATION_REPORT.md](docs/EVALUATION_REPORT.md).

| Experiment | Strategy | Chunk Lines | File Headers | Hit@1 | Hit@5 | MRR@5 | Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Vector-Only Baseline | `VECTOR_ONLY` | 80 | No | 27.8% | 91.7% | 0.4856 | 84.0% | 18.40 | 2011.9 |
| Hybrid + RRF | `HYBRID_RRF` | 80 | No | 38.9% | 97.2% | 0.6375 | 93.1% | 23.24 | 2041.3 |
| Hybrid + RRF + File Headers | `HYBRID_RRF` | 80 | Yes | 47.2% | 100.0% | 0.6944 | 93.1% | 20.40 | 2009.6 |
| Hybrid + Reranking | `HYBRID_RERANK` | 80 | No | 41.7% | 100.0% | 0.6491 | 97.9% | 22.79 | 1995.7 |
| Chunk Size 120L (RRF) | `HYBRID_RRF` | 120 | No | 47.2% | 97.2% | 0.7083 | 93.8% | 16.35 | 1846.6 |

Key takeaways:
- Moving from `VECTOR_ONLY` to `HYBRID_RRF` lifted Hit@5 from `91.7%` to `97.2%` and MRR@5 from `0.4856` to `0.6375`.
- Adding file-path headers to chunks with `HYBRID_RRF` reached `100.0%` Hit@5 and boosted Hit@1 from `38.9%` to `47.2%`.
- Adding reranking (`HYBRID_RERANK`) achieved `100.0%` Hit@5 across all 8 evaluation categories with `97.9%` keyword coverage.

---

## Screenshots

### Authentication (Login / Register)
![Coderithm Login and Registration](docs/screenshots/01-login-register.png)

### Engineering Overview Dashboard
![Coderithm Dashboard](docs/screenshots/02-dashboard.png)

### Repository Management
![Coderithm Repository Management](docs/screenshots/03-repositories.png)

### Repository Indexing Progress & Skipped File Telemetry
![Coderithm Indexing Progress](docs/screenshots/04-indexing-progress.png)

### AI Engineering Workspace (SSE Streaming + Developer Debug Panel)
![Coderithm AI Engineering Workspace](docs/screenshots/05-ai-chat-workspace.png)

### Persisted Conversation History
![Coderithm Conversation History](docs/screenshots/06-conversation-history.png)

---

## Configuration Reference

| Variable | Default | Description |
|---|---|---|
| `WEB_PORT` | `5173` | Host port exposed by `coderithm-web` Nginx container |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:3000,http://localhost,http://127.0.0.1:5173,http://127.0.0.1:3000,http://127.0.0.1` | Allowed frontend origins |
| `JWT_SECRET` | *(required)* | HS256 signing secret (minimum 32 bytes, high entropy) |
| `JWT_ACCESS_EXPIRATION_SECONDS` | `900` | Access token lifetime (seconds) |
| `JWT_REFRESH_EXPIRATION_SECONDS` | `604800` | Refresh token lifetime (seconds) |
| `SECURITY_MAX_REQUEST_BYTES` | `262144` | Maximum allowed HTTP request body size (bytes) |
| `AUTH_RATE_LIMIT_ENABLED` | `true` | Enable Bucket4j + Redis rate limiting on auth endpoints |
| `GEMINI_API_KEY` | *(required for live embedding)* | Gemini Embeddings API key |
| `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-001` (Compose / `.env.example`) | 768-dimensional Gemini embedding model (`outputDimensionality=768`) |
| `GEMINI_EMBEDDING_BATCH_SIZE` | `24` | Documents per batch (`16`–`32`) |
| `GROQ_API_KEY` | *(required for live chat)* | Groq API key for chat completion |
| `GROQ_CHAT_BASE_URL` | `https://api.groq.com/openai` | Groq OpenAI-compatible base URL |
| `GROQ_CHAT_MODEL` | `openai/gpt-oss-120b` (Compose / `.env.example`) | Groq chat completion model |
| `RAG_VECTOR_TOP_K` | `20` | pgvector cosine candidates before fusion |
| `RAG_KEYWORD_TOP_K` | `20` | PostgreSQL FTS + exact identifier candidates |
| `RAG_FINAL_TOP_K` | `5` | Final RRF-merged context chunks |
| `RAG_CACHE_ENABLED` | `true` | Enable Redis exact question caching (`hash(repo_id + normalized_question)`) |
| `RAG_RATE_LIMIT_CAPACITY` | `20` | Token bucket burst capacity per user |
| `MCP_SERVER_URL` | `http://localhost:8081` (`http://coderithm-mcp-server:8081` in Compose) | Base URL of `coderithm-mcp-server` |
| `MCP_DB_USERNAME` | `coderithm_readonly` | Read-only PostgreSQL account used by MCP SQL tools |
| `MCP_SQL_MAX_ROWS` | `50` | Maximum rows returned by `run_readonly_sql` |
| `GITHUB_TOKEN` | *(optional for reads, required for `create_issue`)* | GitHub personal access token for `coderithm-mcp-server` |

---

## Known Limitations

- **Public GitHub repositories only for code ingestion:** `GitUrlValidator` restricts cloning to `https://github.com/{owner}/{repo}` over public HTTPS without private Git SSH/PAT auth during JGit clone.
- **GitHub write actions require `GITHUB_TOKEN`:** Read-only GitHub MCP tools (`list_open_prs`, `get_pr_summary`, `search_issues`) work for public repos without a token (subject to GitHub unauthenticated rate limits), whereas confirming `create_issue` requires a valid `GITHUB_TOKEN`.
- **In-memory bounded ingestion queue:** Ingestion jobs use a single-node bounded Spring `ThreadPoolTaskExecutor` (core 2, max 2, queue 4) rather than a distributed message broker; in-flight jobs do not automatically resume across container restarts.
- **Heuristic secret masking:** The ingestion secret scanner and LLM PII/secret masker rely on deterministic pattern rules rather than deep entropy/cloud DLP classification.
- **Offline benchmark embedding model:** `docs/EVALUATION_REPORT.md` measures retrieval quality cleanly across all strategies using `DeterministicTestEmbeddingModel` so numbers are reproducible without external API variability.

---

## Development Status

- [x] Phase 0 — Project scaffolding and infrastructure
- [x] Phase 1 — Authentication (JWT + refresh rotation) and repository management
- [x] Phase 2 — Repository ingestion engine (JGit cloning, filtering, secret detection, chunking)
- [x] Phase 3 — Embeddings and vector storage (Spring AI `EmbeddingModel`, Gemini 768-d, `pgvector` HNSW)
- [x] Phase 4 — RAG chat and hybrid retrieval (pgvector + PostgreSQL FTS + RRF, Groq `ChatClient`, grounded citations)
- [x] Phase 5 — SSE streaming (`POST /api/chat`), Redis exact cache & conversation memory, Bucket4j rate limiting
- [x] Phase 6 — MCP server and agent integration (`coderithm-mcp-server`, dynamic SSE discovery, `QUESTION`/`ACTION`/`BOTH` routing, HITL approval & audit logging)
- [x] Phase 7 — Application-wide security review & hardening (prompt injection defense, secret & PII masking, SSRF DNS/IP validation, SQL hardening, auth rate limiting, request size limits, security headers, output sanitization, safe exception & log handling)
- [x] Phase 8 — RAG evaluation harness (`36`-question golden dataset, Hit@K, MRR, keyword coverage, latency, token usage) & Actuator/Micrometer/Prometheus/Grafana observability
- [x] Phase 9 — React + Vite + Tailwind frontend (`coderithm-web`), Developer Debug Panel, Docker Compose full-stack integration, verified E2E tests, and live UI screenshots

---

## License

Private — All rights reserved.
