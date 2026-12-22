# APIScope AI Service (Python)

The AI half of APIScope, split out of the Java app: LLM chat (RAG over
scanned endpoints), embeddings + hybrid retrieval, model catalogues,
runtime LLM settings, usage counters, and LLM-only mock-data
generation. The Java app scans endpoints and calls this service over
a small internal HTTP API; the UI keeps talking to Java.

Light by design: a small direct ASGI app on uvicorn + httpx (no web
framework, no pydantic), SQLite + the sqlite-vec extension for
vector KNN, no LangChain, no numpy (BM25/fusion/rerank are plain
Python over hundreds of endpoints). Provider
clients are one file each (`apiscope_ai/providers/ollama.py`,
`openai.py`, `groq.py`, `gemini.py`) over a shared OpenAI-compatible
transport where the wire protocol is shared. Gemini is a dedicated
module over Google's REST endpoints (OpenAI-compatible
`v1beta/openai` for chat/streaming/embeddings, native `v1beta/models`
for listing) — the `google-genai` SDK is deliberately not used: native
REST covers everything and stays lighter.

## Run

```bash
cd apiscope-ai-service
python3 -m venv .venv
.venv/bin/pip install .
APISCOPE_LLM_PROVIDER=ollama .venv/bin/python -m apiscope_ai
# or: .venv/bin/apiscope-ai-service
```

Binds `APISCOPE_AI_HOST`:`APISCOPE_AI_PORT` (default
`127.0.0.1:8765`). Python 3.11+. Or run the Docker image:
`docker build -t apiscope-ai-service .` here, or
`docker compose up -d ai-service` at the repo root (loopback-published,
non-root, `/data` volume for the index, healthcheck on `/health`).

For local Ollama, pull the models first (never pulled automatically):

```bash
ollama pull llama3.2
ollama pull nomic-embed-text
```

## Configuration (environment only)

See [`.env.example`](.env.example) for the full list with defaults.
Numeric values outside their documented range are a startup error
(plain-English message naming the variable), never silently clamped.
The important ones:

| Variable | Default | Meaning |
|---|---|---|
| `APISCOPE_AI_HOST` / `APISCOPE_AI_PORT` | `127.0.0.1` / `8765` | Bind address |
| `APISCOPE_AI_TOKEN` | unset | Shared secret; when set, `/internal/v1/*` needs header `X-APIScope-AI-Token`. A non-loopback `APISCOPE_AI_HOST` without a token logs a loud startup warning (the Docker image binds `0.0.0.0` in-container and relies on loopback publishing or a token) |
| `APISCOPE_LLM_PROVIDER` | unset | `ollama` \| `openai` \| `groq` \| `gemini`; unset = AI not configured |
| `APISCOPE_LLM_EMBEDDING_PROVIDER` | chat provider (groq → ollama) | Embedding provider |
| `APISCOPE_LLM_CHAT_MODEL` / `APISCOPE_LLM_EMBEDDING_MODEL` | provider default | Model overrides |
| `APISCOPE_LLM_API_KEY` / `APISCOPE_LLM_EMBEDDING_API_KEY` | unset | Generic keys for the selected provider only — never sent to another provider's host (model listing pairs each key with its own provider's base URL) |
| `APISCOPE_LLM_BASE_URL` / `APISCOPE_LLM_EMBEDDING_BASE_URL` | provider default | Generic base URLs |
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Ollama endpoint (no key) |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` | — / `https://api.openai.com/v1` | OpenAI |
| `GROQ_API_KEY` / `GROQ_BASE_URL` | — / `https://api.groq.com/openai/v1` | Groq (chat only) |
| `GEMINI_API_KEY` / `GEMINI_BASE_URL` | — / `https://generativelanguage.googleapis.com/v1beta/openai/` | Gemini |
| `APISCOPE_SQLITE_VEC_PATH` | `./apiscope-vector-store.db` | SQLite + sqlite-vec vector DB file (WAL) |
| `APISCOPE_VECTOR_STORE_PATH` | — | Legacy path; honoured by mapping `.json` → `.db` (old JSON store is not migrated — Java re-syncs) |
| `APISCOPE_AI_MAX_BODY_BYTES` | `33554432` | Request body cap for documents/sync (other routes cap at 1 MiB); over → 413 |
| `APISCOPE_LLM_MAX_CONCURRENCY` / `APISCOPE_LLM_MAX_CONNECTIONS` | `8` / `20` | Provider call semaphore / shared connection pool size |
| `APISCOPE_LLM_MODELS_CACHE_TTL_SECONDS` | `60` | Model catalogue cache TTL (0 = off; entered keys are never cached) |
| `APISCOPE_EMBEDDING_CACHE_MAX_ENTRIES` | `256` | Embedding cache size (0 = off) |
| `APISCOPE_LLM_MAX_RESPONSE_BYTES` / `APISCOPE_LLM_MAX_STREAM_LINE_BYTES` / `APISCOPE_LLM_MAX_STREAM_TOTAL_BYTES` | `8388608` / `1048576` / `16777216` | Provider response caps (POST body / streaming line / whole stream); oversize is rejected, not buffered |
| `APISCOPE_VECTOR_DB_QUARANTINE_RETENTION` | `5` | Corrupt-DB quarantine sets kept beside the DB file |
| `APISCOPE_PARENT_PID` / `APISCOPE_PARENT_POLL_SECONDS` | unset / `2` | Embedded mode: exit gracefully if the parent (Java) process dies; unset = external mode |
| `APISCOPE_TOP_K` | `5` | Endpoints passed to the LLM |
| `APISCOPE_RETRIEVAL_CANDIDATE_POOL_SIZE` | `20` | Keyword/vector candidate pool |
| `APISCOPE_RETRIEVAL_MIN_SCORE` | `0.15` | Drop candidates below this score |
| `APISCOPE_LLM_TIMEOUT_SECONDS` | `180` | Provider call timeout (connect capped at 10s) |
| `APISCOPE_LLM_MODELS_TIMEOUT_SECONDS` | `10` | List-models timeout (whole pagination) |
| `APISCOPE_LLM_MODELS_PAGE_SIZE` | `100` | Gemini catalogue page size |
| `APISCOPE_LLM_USAGE_MAX_ENTRIES` | `100` | Usage counter combinations tracked |
| `APISCOPE_LLM_RUNTIME_CONFIG_ENABLED` | `true` | Allow UI runtime LLM settings |
| `APISCOPE_SYSTEM_PROMPT` | built-in | Custom chat prompt; must contain `{context}` |

Provider defaults: ollama chat `llama3.2`, embedding
`nomic-embed-text`; openai `gpt-4o-mini` / `text-embedding-3-small`;
groq `llama-3.3-70b-versatile` (no embeddings — pairs with ollama);
gemini `gemini-4-hydrogen` / `gemini-embedding-001`.

API keys are never persisted, logged, or echoed. Runtime keys from
the UI live in memory only; restarting reverts to environment config.

## Internal API

All errors are plain English: `{"error": "...", "kind": "..."}`.

| Route | Notes |
|---|---|
| `GET /health` | Unauthenticated liveness, `{"status":"ok"}` only |
| `GET /ready` | Unauthenticated readiness: 200 `{status:"ready",indexState}` once the vector store has loaded, else 503 |
| `GET /internal/v1/metrics` | Counters: HTTP requests/errors/latency buckets, provider calls/errors, catalogue/embedding cache hits, store recoveries, index state |
| `GET /internal/v1/index` | `{state, documentCount (indexed/searchable), retainedDocumentCount (last synced set), error, lastIndexedAt, chat:{provider,model,configured,keyConfigured,source}, embedding:{...}}`; state is `empty\|indexing\|ready\|failed`, source is `runtime\|environment\|none` |
| `POST /internal/v1/documents/sync` | Full-set sync `{documents:[{id,text,metadata}], fingerprint, force}` → `202 {state, documentCount, retainedDocumentCount}`; embeds new/changed (every document when `force`, e.g. manual reindex — one job, never embedded twice), reuses unchanged vectors, deletes missing, persists |
| `POST /internal/v1/index/reindex` | Re-embed all retained documents in the background → `202` |
| `POST /internal/v1/chat` | `{question, history:[{role,content}]}` → `{answer, sources:[{method,path,serviceName}]}` |
| `POST /internal/v1/chat/stream` | SSE: `sources` (JSON array), `token` (text), `error` (`{error,kind}` JSON), `done` (`[DONE]`) |
| `POST /internal/v1/mock-data` | `{endpoint: <ApiEndpointMetadata JSON>}` → `{source, provider, message, values:{pathParams,queryParams,headers,body}}`; LLM-only, no fallback |
| `GET /internal/v1/models?provider=gemini` | Models the configured key can use, configured ones marked |
| `POST /internal/v1/models` | `{provider, apiKey}` entered-key listing, one call, key never stored/logged/echoed |
| `GET /internal/v1/config` | Effective chat/embedding config + provider options (Java shape) |
| `POST /internal/v1/config/chat` \| `/embedding` | `{provider, model, apiKey}` apply runtime override (blank key = keep configured) |
| `POST /internal/v1/config/chat/clear` \| `/embedding/clear` | Revert to environment; embedding apply/clear triggers background reindex (`reindexTriggered: true`) |
| `GET /internal/v1/usage` | Counters per provider/model/capability |
| `POST /internal/v1/usage/reset` | Clear counters |

Chat error kinds: `llm-not-configured` (503), `index-not-ready`
(503, only when nothing is indexed yet — a previously indexed set keeps
serving while a reindex runs or after it fails), `llm-error` (502).
Streaming sends `sources`, then `token`s, then `done`; a failure sends
an `error` event (`{error, kind}`) followed by `done`. Mock-data: `llm-not-configured` (503),
`llm-error` / `llm-invalid` (502). Models: `llm-not-configured`
(503), `llm-key-rejected` / `llm-unreachable` / `llm-error` (502).
Config: `llm-config` (400/403). Auth: `unauthorized` (401).
Validation: `validation` (400).

## Behaviour notes (ported from Java)

- **Ingestion**: structured endpoint documents as-is; deterministic
  IDs come from Java. Sync reuses vectors for unchanged id+text,
  deletes missing documents, and persists to SQLite (WAL) in one
  transaction: documents + metadata in a table, vectors in a
  sqlite-vec `vec0` cosine table, embedding identity (provider+model+base URL)/dimension +
  fingerprint (IDs + text + metadata, always computed by this
  service — a caller-supplied fingerprint is never trusted) in a
  meta table. `documentCount` counts indexed
  (searchable) documents; `retainedDocumentCount` counts the last
  synced set kept for reindex/recovery. If this service restarts
  empty, the Java app's reconciliation re-syncs automatically.
  An embedding identity/dimension change keeps the document texts,
  drops the stale vectors and re-embeds; a corrupt DB file is
  quarantined (`*.quarantined-<timestamp>`) and recreated empty.
  Embedded mode is single-process: one service process owns the DB
  file.
- **Retrieval**: BM25 keyword + sqlite-vec KNN cosine, reciprocal-rank
  fusion, metadata rerank boosts, min-score, service+method+path
  dedupe, follow-up query expansion from history. Vector failure
  degrades to keyword-only.
- **Production**: one shared httpx connection pool with a provider
  concurrency semaphore and capped response bodies; indexing embeds
  in bounded parallel and one failed job never kills the worker; catalogue TTL cache (entered keys never
  cached); embedding cache + request coalescing for repeated text
  (force reindex bypasses it); correlation IDs
  (`X-Correlation-ID`/`X-Request-ID` accepted, echoed, in the
  structured request log — bodies/keys never logged); payload caps;
  graceful shutdown checkpoints the DB; optional parent-death
  watchdog for embedded mode.
- **Chat**: same system prompt and boundaries (cite `[METHOD] /path`,
  `Assumption:` for anything beyond context, exact not-found
  sentence), prompt-injection guard, sources attached server-side.
- **Mock data**: LLM-only with strict validation — known names only,
  type coercion, constraint checks, header allowlist, secret fields
  replaced with placeholders (`test-password-123`, …), completeness
  required. No fallback values, ever.
- **Catalogues**: Ollama `/api/tags`, OpenAI/Groq `{base}/models`,
  Gemini native `v1beta/models` with `x-goog-api-key` header and
  pagination. Configured markers ignore `models/` prefixes and
  `:latest` tags (`llama3.2` marks `llama3.2:latest`).
- **Usage**: requests/successes/errors plus token totals only where
  the provider reported them; bounded entries with an `other`
  overflow bucket.

## Tests

```bash
.venv/bin/pip install ".[dev]"
.venv/bin/pytest
```

Tests stub every provider call with httpx transports — no network,
no real keys. The ASGI test client is a tiny in-repo helper
(`tests/conftest.py`), so tests need no web framework either.
