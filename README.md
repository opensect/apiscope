
# APIScope

[![CI](https://github.com/opensect/apiscope/actions/workflows/ci.yml/badge.svg)](https://github.com/opensect/apiscope/actions/workflows/ci.yml)

**APIScope** turns static API documentation (like Swagger) into an interactive AI agent. It has two parts: a **Spring Boot starter** (Java) that scans your REST endpoints and serves a built-in web UI at `/apiscope/`, and a **Python AI service** (`apiscope-ai-service/`, bundled inside the starter JAR and auto-started as a loopback child process by default) that does everything AI — LLM chat (RAG over your endpoints), embeddings and the vector index, model catalogues, runtime LLM settings, usage counters, and mock-data generation. The Java app contains **no AI code, no provider SDKs and no API keys** (Spring AI is not used at all); it syncs endpoint documents to the AI service over a small internal HTTP API and proxies the UI's AI calls to it. If the AI service is down, misconfigured or disabled, your app still starts and the UI explains what to fix in plain English — Explorer, API Testing, Flow Tracer and graphs keep working; invalid Java property *values* fail startup validation with a clear message, like any Spring Boot configuration error.

**What you get:**

- **AI Chat** — ask questions about your APIs in plain English; answers cite the exact endpoints used, label assumptions, and say "not found" instead of inventing endpoints. Hybrid vector + keyword retrieval with reranking.
- **API Explorer** — every endpoint with inputs, outputs, constraints, deprecation and auth badges.
- **API Testing** — send real requests to your own app from the UI, with **LLM-generated mock data** filling the fields from what the API takes as input.
- **Flow Tracer** — watch the live method-call + SQL chain as an endpoint executes, and **distributed tracing** across microservices with OpenTelemetry-compatible trace context (service-to-service latency, failures, trace IDs).
- **Interactive Graph** — click through live service topology (animated traffic flow, error/latency heat), a function-call graph that lights up as a request executes, endpoint traffic charts, the Spring bean dependency graph, and the database schema linked to endpoints. Every node fetches live data from the backend.
- **Your choice of LLM** — Ollama (local, free), OpenAI, Groq or Google Gemini, one small provider file each in the Python AI service (Gemini included: chat, streaming, embeddings and model listing over Google's REST endpoints, no Google SDK needed). Provider keys live only in the AI service, never in your Java app.
- **Failures are visible** — in-chat banners and per-view error states show backend/index/provider health in plain English where it matters. No silent failures.
- **Configure the LLM from the UI** — the LLM Settings dialog (gear icon) sets the chat and embedding provider, model and API key at runtime in the AI service, fetches the models your key can use so you can pick one, and shows LLM usage (requests and provider-reported tokens). Keys are held in the AI service's memory only and never returned.
- **Works for monoliths and microservices** — all common controller styles, parameter types and DTO shapes; hundreds of endpoints are fine.
- **Multi-service index** — optionally aggregate peer services' endpoints into one chat/Explorer (embedded in the AI service, service-labelled, stale-safe when a peer is down).
- **Protected by default** — reindex, mock generation and execute endpoints require loopback, an admin token, or a logged-in user; read-only views keep working (see [Security](#security) for exactly which reads are open).

---

## Table of Contents
- [Architecture](#architecture)
- [Prerequisites](#prerequisites)
- [Project Structure](#project-structure)
- [Setup & Running](#setup--running)
- [Add APIScope to Your Own App](#add-apiscope-to-your-own-app)
- [Running the Sample App](#running-the-sample-app)
- [Running the UI (Development)](#running-the-ui-development)
- [Accessing the Agent](#accessing-the-agent)
- [API Endpoints](#api-endpoints)
- [What's New](#whats-new)
- [LLM Providers](#llm-providers)
- [Configuration Reference](#configuration-reference)
- [Compatibility](#compatibility)
- [Distributed Tracing](#distributed-tracing)
- [Interactive Graph](#interactive-graph)
- [Multi-Service Aggregation](#multi-service-aggregation)
- [How Chat Retrieval Works](#how-chat-retrieval-works)
- [Security](#security)
- [System Design](#system-design)
- [Production](#production)
- [Contributing](#contributing)
- [Known Limits](#known-limits)
- [Known Issues & Fixes](#known-issues--fixes)
- [What Is It?](#what-is-it)
- [Use Case: Streamlining Microservice Integration](#use-case-streamlining-microservice-integration)

---

## Architecture

```
Browser ──► Spring Boot app + APIScope starter (Java 21)
              │  scans endpoints, serves UI at /apiscope/,
              │  Explorer / API Testing / Flow / graphs / tracing
              │  syncs endpoint documents, proxies AI calls
              ▼  loopback HTTP /internal/v1  (random per-launch token embedded;
              │                               shared token in external mode)
            APIScope AI service (Python 3.11+, small ASGI app + uvicorn)
              │  embedded: auto-started child process (default)
              │  external: separately run process / Docker (production)
              │  chat (RAG) · embeddings · vector index (SQLite + sqlite-vec)
              │  model catalogues · LLM settings · usage · mock data
              ▼
            LLM provider: Ollama / OpenAI / Groq / Gemini
```

**Why the split?** AI dependencies (provider SDKs, vector stores) are heavy and fast-moving; your Java app should not carry them. The starter stays small and key-free. In embedded mode Java extracts the bundled Python source (a single zipapp) to a per-user cache, installs its pinned dependencies once into a cached venv, and launches it on a free loopback port with a random token — host boot never blocks on it. In external mode the AI service can be restarted, upgraded or pointed at a different provider without touching the host app. Either way, a down AI service degrades only the AI features — never the host. Document sync retries in the background, and if the AI service restarts with an empty index the Java app re-syncs its documents automatically (no Java restart). One AI service serves one document set: give each aggregating app its own AI service.

What runs where:

| Piece | Runs | Owns |
|-------|------|------|
| `apiscope-spring-boot-starter` (+ core/flow shaded in) | Inside your Spring Boot app | Endpoint scanning, UI, Explorer, API Testing execute, Flow Tracer, tracing, graphs, security/rate limiting, document sync + AI proxying |
| `apiscope-ai-service` | Embedded child process by default; separate process/Docker in external mode | LLM providers and keys, embeddings, sqlite-vec index file, hybrid retrieval, chat, mock data, model lists, runtime settings, usage |
| Ollama (optional) | Separate local process | Local chat/embedding models when you pick the `ollama` provider |

The internal API (Java → AI service; full detail in
[`apiscope-ai-service/README.md`](apiscope-ai-service/README.md)). Every
error is plain-English `{error, kind}`:

| Route | Notes |
|-------|-------|
| `GET /health` | Unauthenticated, `{"status":"ok"}` only |
| `GET /internal/v1/index` | `{state, documentCount (indexed/searchable), retainedDocumentCount, error, lastIndexedAt, chat:{provider,model,configured,keyConfigured,source}, embedding:{...}}`; state `empty\|indexing\|ready\|failed`, source `runtime\|environment\|none` |
| `POST /internal/v1/documents/sync` | Full-set sync `{documents, fingerprint, force}` → `202`; embeds new/changed (all when `force`), reuses unchanged vectors, deletes missing, persists |
| `POST /internal/v1/index/reindex` | Re-embed retained documents in the background → `202` |
| `POST /internal/v1/chat` / `/chat/stream` | `{question, history}` → `{answer, sources}` / SSE `sources` → `token` → `done` (`error` event on failure, then `done`) |
| `POST /internal/v1/mock-data` | LLM-only mock inputs, no fallback |
| `GET\|POST /internal/v1/models` | Model catalogue (POST carries an entered key, never stored) |
| `GET /internal/v1/config`, `POST .../config/chat\|embedding[/clear]` | Runtime LLM settings; embedding changes reindex in the service |
| `GET /internal/v1/usage`, `POST .../usage/reset` | Usage counters |

---

## Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Java | 21+ (to build this repo and for host apps — the starter is Java 21 bytecode and uses virtual threads) | [Download](https://adoptium.net/) |
| Maven | 3.9+ (no Maven wrapper is bundled; install Maven yourself) | [Download](https://maven.apache.org/download.cgi) |
| Python | 3.11+ | For the AI service (`apiscope-ai-service/`) |
| Node.js | 20+ (CI uses 24) | Only needed for UI development |
| Ollama | Latest | Only for the local LLM provider — [Download](https://ollama.com/download) |



---

## Project Structure

```
APIScope/
├── apiscope-core/                 # Scanning, status, security, AI-service client
├── apiscope-flow/                 # Flow Tracer (execution tracing)
├── apiscope-spring-boot-starter/  # Auto-configuration & bundled UI (what you depend on)
├── apiscope-ai-service/           # Python AI service: LLM, embeddings, index, chat
├── apiscope-sample-app/           # Runnable demo application
├── apiscope-ui/                   # React frontend source (Vite)
└── docker-compose.yml             # Optional: AI service (+ Ollama/sample profiles)
```

---

## Setup & Running

### 1. Clone the Repository

```bash
git clone https://github.com/opensect/apiscope.git
cd apiscope
```

### 2. Build the Project

```bash
mvn clean install -DskipTests
```

This builds all modules in order: `core` → `flow` → `spring-boot-starter` → `sample-app`, and installs the starter into your local Maven repository. To run the test suite: `mvn test`.

---

### 3. Run it (embedded AI service starts automatically)

> Embedded mode is the default: with Python 3.11+ installed, the Java
> app extracts and starts the bundled AI service itself — nothing to
> start by hand. The first run installs the AI service's pinned Python
> dependencies once into a cache venv (needs network or a pip cache);
> later starts reuse it. You still pick an LLM provider: Ollama below
> runs entirely on your machine — no API key, no cost — or configure a
> cloud provider in LLM Settings / environment (see
> [LLM Providers](#llm-providers)).

**Step 1:** Install Ollama from [https://ollama.com/download](https://ollama.com/download), pull the models (one-time; never pulled automatically), and start it:

```bash
ollama pull llama3.2
ollama pull nomic-embed-text
ollama serve
```

**Step 2:** Run the sample app (or your own app with the starter). The
embedded AI service starts with it; watch the log line
`[APIScope] Embedded AI service ready ...` or `GET /apiscope/api/status`
(`aiService.mode` / `aiService.state`):

```bash
cd apiscope-sample-app
APISCOPE_LLM_PROVIDER=ollama mvn spring-boot:run
```

(The embedded AI service receives an allowlisted slice of the Java
process environment — `APISCOPE_*` settings and the documented
provider key variables such as `GEMINI_API_KEY` — so
`APISCOPE_LLM_PROVIDER` set here reaches it, while unrelated host
secrets do not; Java overrides the child's host/port/token/index
path. Without a provider, AI Chat reports "not
configured" in plain English and everything else still works. You can
also pick a provider later in LLM Settings, with no restart.)

Then open <http://localhost:8080/apiscope/>. The app scans its endpoints, syncs them to the AI service, and AI Chat answers once the index is `ready`. If Python 3.11+ is missing, the app still starts and the UI explains how to install Python or switch to an external AI service.

**External mode (recommended for production):** run the AI service yourself and point Java at it:

```bash
cd apiscope-ai-service
python3 -m venv .venv
.venv/bin/pip install .
APISCOPE_LLM_PROVIDER=ollama APISCOPE_AI_TOKEN=<choose-a-secret> .venv/bin/python -m apiscope_ai
```

```properties
apiscope.ai-service.mode=external
apiscope.ai-service.base-url=http://127.0.0.1:8765
apiscope.ai-service.token=<same secret as APISCOPE_AI_TOKEN>
```

**Optional Docker:** `docker compose up -d ai-service` runs just the AI service (loopback-published, data in a named volume); `--profile ollama` adds Ollama, and `--profile sample` adds the sample app (build its jar first with `mvn clean package -DskipTests`). Compose is a convenience, never required. See `docker-compose.yml` for the provider/token environment variables.

---

## Add APIScope to Your Own App

APIScope is not on Maven Central yet, so first build and install it locally
(`mvn clean install -DskipTests` above), then add the starter to your
Spring Boot 3.x app on **Java 21+**:

```xml
<dependency>
    <groupId>io.github.tharun423</groupId>
    <artifactId>apiscope-spring-boot-starter</artifactId>
    <version>1.0.4</version>
</dependency>
```

That is the only dependency your app needs — no provider SDK, no Spring
AI, no API keys in Java. With **Python 3.11+** on the machine, AI
features work with zero extra configuration: the starter embeds the
Python AI service, starts it as a loopback child process with a random
token, and stops it on shutdown. First run installs its pinned Python
dependencies once into a per-user cache (`~/.cache/apiscope/ai-service`
on Linux, `~/Library/Caches/apiscope/ai-service` on macOS,
`%LOCALAPPDATA%\APIScope\ai-service` on Windows; override with
`apiscope.ai-service.embedded.cache-dir`). Later starts reuse the cache.

Modes (`apiscope.ai-service.mode`):

```properties
# embedded (default) — Java auto-starts the bundled Python service
# apiscope.ai-service.mode=embedded
# apiscope.ai-service.embedded.lazy=true   # start on first AI use instead of at boot

# external (recommended for production) — you run the AI service
apiscope.ai-service.mode=external
apiscope.ai-service.base-url=http://ai-service-host:8765
apiscope.ai-service.token=<same value as APISCOPE_AI_TOKEN in the AI service>

# disabled — no AI features, everything else keeps working
# apiscope.ai-service.mode=disabled
```

Migration: if `mode` is unset but you already set a non-default
`base-url` or a `token`, external mode is inferred, so existing
separate-service setups keep working unchanged.

Start your app and open `http://localhost:8080/apiscope/` (`/` and
`/apiscope` redirect there, context-path aware). Your endpoints are
scanned and synced to the AI service automatically; AI-service/provider/
key/peer misconfiguration (service down, missing API key, embedding
model down, peer unreachable) never stops your app starting — the UI and
status endpoint explain what to fix, and everything non-AI keeps
working. Invalid property values are different: they fail startup
validation with a clear message, so a typo'd limit cannot silently do
the wrong thing. Host-provided Spring AI `ChatModel`/`EmbeddingModel`/
`VectorStore` beans are **not** used any more — the AI service owns
models and the vector index (see [Known Limits](#known-limits)).

Optional switches: `apiscope.flow.enabled=true` for the Flow Tracer,
`apiscope.tracing.enabled=true` for distributed tracing,
`apiscope.peers=billing=http://billing:8080,user=http://user:8080` to
aggregate peer services into one index (see
[Multi-Service Aggregation](#multi-service-aggregation)), and
`apiscope.admin-token` to allow protected actions from non-local callers.
See the [Configuration Reference](#configuration-reference).

---

## Running the Sample App

Once started, the backend runs on **http://localhost:8080**. The
embedded AI service starts automatically with it (Python 3.11+
required) for AI Chat and
mock data; without it the sample still boots and Explorer / API Testing
/ Flow / graphs work.

The sample app's **code** is independent of APIScope: no APIScope
annotations, imports or API calls anywhere in the sample source. The only
coupling is the starter dependency in `apiscope-sample-app/pom.xml` (plus
the APIScope parent POM and `apiscope.*` settings in
`application.properties`). Delete the starter dependency and those
settings and it is still a fully working Spring Boot app. That is the
point: it shows what a real host application looks like, with APIScope
observing it from the outside.

Beyond the original demo controllers, the sample app implements the
techniques a real project uses, all inside the same app (no extra module):

- **Downstream billing area** (`/api/v1/billing/**`): layered
  controller → service → repository, DTO records with Bean Validation, a
  manual DTO mapper, JPA entities, pagination/sorting (`Page<T>`),
  idempotent creates (`Idempotency-Key` header), refunds with balance
  checks, multipart attachment upload, `@Cacheable` reads with eviction on
  write, async application events (invoice-created → receipt notification),
  `@ConfigurationProperties`, a global `@RestControllerAdvice` error body,
  and Actuator health/info/metrics (the downstream check gates the
  readiness health group only, so a down downstream never fails liveness).
- **Service-to-service clients**: eight demo endpoints (create + fetch per
  technique) call the downstream billing service over real HTTP.
  `sample.downstream.base-url` defaults to the app's own address, so **one
  instance demonstrates everything** via self-calls; point it at a second
  instance and the same code makes true cross-service calls. Connect/read
  timeouts come from configuration, correlation id / idempotency key /
  Authorization headers propagate downstream, the downstream status
  (201 create vs 200 idempotent replay), `Location` and `X-Request-Id`
  propagate back, redirects are not followed, downstream 4xx passes
  through (error detail capped), and a down, hung or undecodable
  downstream returns a clean `502` — the app stays up. With a random port
  (`--server.port=0`) the default self-call URL cannot know the real port,
  so set `sample.downstream.base-url` explicitly in that case.

| Demo endpoint | Technique |
|---|---|
| `POST/GET /api/v1/demo/clients/rest-template/invoices[/{id}]` | RestTemplate (classic synchronous client) |
| `POST/GET /api/v1/demo/clients/rest-client/invoices[/{id}]` | RestClient (Spring Framework 6 fluent client) |
| `POST/GET /api/v1/demo/clients/web-client/invoices[/{id}]` | WebClient (reactive client, bounded block in MVC) |
| `POST/GET /api/v1/demo/clients/feign/invoices[/{id}]` | OpenFeign (declarative interface client) |
| `POST/GET /api/v1/billing/invoices[/{id}]`, `POST/GET /api/v1/billing/invoices/{id}/refunds` | Downstream billing API the clients call |
| `POST /api/v1/billing/invoices/{id}/attachment` | Multipart file upload |
| `GET /api/v1/billing/notifications/recent` | Async event processing result |

```bash
# One instance: downstream defaults to itself
curl -X POST http://localhost:8080/api/v1/demo/clients/feign/invoices \
  -H 'Content-Type: application/json' \
  -d '{"customerName":"Alice Johnson","customerEmail":"alice@example.com",
       "amount":499.00,"currency":"INR"}'
```

### Two instances: aggregation + distributed tracing demo

Run the same app twice — `payment-service` calling `billing-service` — to
see multi-service aggregation and a merged cross-service trace:

```bash
# Terminal 1: downstream billing instance (peer only — its own AI
# features are off; the aggregating instance indexes its endpoints)
cd apiscope-sample-app
mvn spring-boot:run -Dspring-boot.run.arguments="\
  --server.port=8081 --spring.application.name=billing-service \
  --apiscope.tracing.enabled=true --apiscope.peer-token=demo-peer-token \
  --apiscope.ai-service.enabled=false"

# Terminal 2: payment instance, downstream + peer pointing at billing
# (AI service running on 127.0.0.1:8765 as in Setup)
mvn spring-boot:run -Dspring-boot.run.arguments="\
  --server.port=8080 --spring.application.name=payment-service \
  --sample.downstream.base-url=http://localhost:8081 \
  --apiscope.tracing.enabled=true \
  --apiscope.peers=billing-service=http://localhost:8081 \
  --apiscope.peer-token=demo-peer-token"
```

Then open `http://localhost:8080/apiscope`: the Explorer/chat index contains
both services' endpoints (labelled by service), and calling any demo
endpoint above produces one trace spanning both services — outbound
RestTemplate/RestClient/WebClient/Feign calls propagate the W3C
`traceparent` automatically when tracing is enabled. Stop the billing
instance and call a demo endpoint again to see the graceful `502`.

### Security demo profile (off by default)

Default boot is completely open (the H2 console is off by default too —
opt in locally with `--spring.h2.console.enabled=true`; it is an
unauthenticated SQL console, so never enable it anywhere shared). With the
`security-demo` profile, billing endpoints require HTTP Basic auth and
refunds require the ADMIN role (`@PreAuthorize`); liveness
(`/actuator/health`, `/api/v1/billing/ping`) stays public. Scope is
billing only: every other demo controller and the APIScope UI/API stay
public, Actuator web exposure drops to health only, and the H2 console is
forced off. CSRF is disabled because the demo is a stateless Basic-auth
API with no session cookie; re-enable it if you add cookie login:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--spring.profiles.active=security-demo"
curl -u user:user123 http://localhost:8080/api/v1/billing/invoices          # 200
curl -u user:user123 -X POST http://localhost:8080/api/v1/billing/invoices/1/refunds \
  -H 'Content-Type: application/json' -d '{"amount":10.00,"reason":"demo"}'  # 403
curl -u admin:admin123 -X POST http://localhost:8080/api/v1/billing/invoices/1/refunds \
  -H 'Content-Type: application/json' -d '{"amount":10.00,"reason":"demo"}'  # 201
```

Demo credentials only (`sample.security.*`, overridable via environment) —
never ship them anywhere real.

---

## Running the UI (Development)

The starter ships with a **pre-built UI** embedded in the JAR — no Node.js needed to run the app.

For UI development only:

```bash
cd apiscope-ui
npm install
npm run dev
```

The dev UI runs on **http://localhost:5173** and proxies API calls to `http://localhost:8080`.

To build and bundle the UI back into the starter:
```bash
npm run build
cd .. && mvn install -DskipTests -pl apiscope-spring-boot-starter -am
```
The `npm run build` step writes the bundle into the starter's static
resources; the Maven install step is what puts the rebuilt bundle into
your local Maven repository so the sample app (or your own app) picks it
up. CI fails if the committed bundle is stale relative to the UI source.

---

## Accessing the Agent

| URL | Description |
|-----|-------------|
| `http://localhost:8080/` | Redirects to `/apiscope/` |
| `http://localhost:8080/apiscope` | Redirects to `/apiscope/` (trailing slash, so relative assets resolve) |
| `http://localhost:8080/apiscope/` | APIScope UI — AI Chat + API Explorer + API Testing + Flow Tracer + Graph |

All of these are context-path aware: under `server.servlet.context-path=/ctx`
the UI lives at `/ctx/apiscope/` and its API calls stay under `/ctx`.

---

## API Endpoints

### APIScope REST API

| Method | URL | Description |
|--------|-----|-------------|
| `GET` | `/apiscope/api/endpoints` | Returns JSON list of scanned REST endpoints — local plus aggregated peers when configured (includes `serviceName`, `pathParams`, `queryParams`, `requestBodyType`, `requestBodyFields`, `responseType`, `responseFields`). When a peer token is configured, remote callers without the peer/admin token or a login get `403` (see [Security](#security)) |
| `GET` | `/apiscope/api/status` | Backend/index/LLM-provider health — index state (`ready`/`indexing`/`failed`/`empty`/`unavailable`), indexed document count, last error, chat & embedding provider/model/key-configured flags, `aiService: {enabled, reachable}`, per-peer aggregation state (labels/counts only, never URLs/token), and protection state. AI blocks come from the AI service; when it is down they report `unavailable`/not-configured with a plain-English `lastError` while `backend` stays `"ok"` |
| `POST` | `/apiscope/api/chat` | RAG chat via the AI service — body: `{"question": "...", "history": [{"role": "user", "content": "..."}]}` (history optional), response: `{"answer": "...", "sources": [{"method": "GET", "path": "/api/users", "serviceName": "user-service"}]}`. Failures are plain-English `{error, kind}`: `503 ai-service-unavailable` (service down/disabled), `503 llm-not-configured`, `503 index-not-ready` (nothing indexed yet — a previous index keeps serving during/after a reindex), `502 llm-error` |
| `POST` | `/apiscope/api/chat/stream` | Streaming RAG chat (SSE: `sources` JSON array first, then `token` events, then `done` with `[DONE]`; a failure arrives as an `error` event whose data is JSON `{error, kind}`, followed by `done`) |
| `POST` | `/apiscope/api/admin/reindex` | Refresh peers + sync documents to the AI service with a forced full re-embedding in one indexing job (rate-limited; protected — loopback, valid `X-ApiScope-Admin-Token`, or logged-in user; see [Security](#security)). `200` means accepted — watch `/status` for `ready` |
| `POST` | `/apiscope/api/testing/execute` | API Testing: run one real request against your own app (protected; see [Security](#security)) |
| `POST` | `/apiscope/api/testing/mock-data` | API Testing: generate mock input values for an endpoint (protected; LLM only, no fallback; never sends anything; optional `serviceName` selects a peer endpoint) |
| `GET` | `/apiscope/api/llm/models?provider=gemini` | List models your API key can use, with capability/token-limit details (see LLM Providers). Readable remotely and rate-limited, because each call spends a request against your key |
| `POST` | `/apiscope/api/llm/models` | Same list, but with an API key entered in LLM Settings (body `{provider, apiKey}`; the key is used for that one call, never stored/logged/echoed; protected like reindex) |
| `GET` | `/apiscope/api/llm/config` | Current effective chat/embedding provider, model, source (`runtime` = set from the UI, `environment` = AI service env vars, `none` = not configured) and key-set flags for LLM Settings — never the keys |
| `POST` | `/apiscope/api/llm/config/chat` | Set runtime chat provider/model/key from the UI (protected; held in the AI service's memory only; overrides its environment until cleared or the AI service restarts) |
| `POST` | `/apiscope/api/llm/config/embedding` | Set runtime embedding provider/model/key (protected; triggers a background reindex because the embedding identity changed) |
| `POST` | `/apiscope/api/llm/config/chat/clear` | Drop the runtime chat override, back to the AI service environment (protected) |
| `POST` | `/apiscope/api/llm/config/embedding/clear` | Drop the runtime embedding override and reindex with the environment model (protected) |
| `GET` | `/apiscope/api/llm/usage` | LLM usage counters per provider/model/capability: requests, successes, errors, provider-reported tokens (unavailable when unreported), last used, since timestamp. Counters only — no prompts, responses or keys |
| `POST` | `/apiscope/api/llm/usage/reset` | Reset the usage counters (protected) |
| `GET` | `/apiscope/api/endpoint-metrics` | Per-endpoint request counts, success rate, response times (when Actuator metrics exist) |
| `POST` | `/apiscope/api/flow/execute` | Flow Tracer: execute an endpoint and start a live trace (protected; needs `apiscope.flow.enabled=true`; a body on a GET/HEAD/OPTIONS execution is rejected with `400`) |
| `GET` | `/apiscope/api/flow/trace/{traceId}` | Flow Tracer: SSE stream of live method/SQL events for a trace (loopback-only read; `allow-remote-access` does not open it) |
| `GET` | `/apiscope/api/flow/traces/{traceId}` | Distributed trace: merged spans from this service + configured peers (loopback-only read; needs `apiscope.tracing.enabled=true`) |
| `GET` | `/apiscope/api/flow/spans/{traceId}` | This service's spans for a trace (peer collection endpoint) |
| `GET` | `/apiscope/api/graph/topology?windowMinutes=60` | Graph: service/database topology aggregated from retained spans (loopback-guarded like trace reads; needs tracing + graph enabled) |
| `GET` | `/apiscope/api/graph/node?service=billing&windowMinutes=60` | Graph: one node's operations + recent traces |
| `GET` | `/apiscope/api/graph/edge-traces?source=payment&target=billing` | Graph: recent traces that travelled one topology edge |
| `GET` | `/apiscope/api/graph/beans` | Graph: Spring bean dependency graph (application beans by layer). Remotely readable and rate-limit exempt, like status/endpoints — see [Security](#security) |
| `GET` | `/apiscope/api/graph/database` | Graph: JPA tables/columns/relations with inferred linked endpoints. Remotely readable and rate-limit exempt |
| `GET` | `/apiscope/api/graph/traffic?windowMinutes=60` | Graph: per-endpoint traffic time-series buckets. Remotely readable and rate-limit exempt |

### API Testing

The **API Testing** tab lets you pick a scanned endpoint, fill its path/query
params, headers and JSON body, and send a real request to your own app.
`POST /apiscope/api/testing/execute` runs it server-side through the same
guarded path as the Flow Tracer: the target is always this application
itself (scheme/host/port are pinned, so it cannot be used as an open proxy,
and peer-service endpoints cannot be executed from here — browsing, chat
and mock data work for peers, Send/Try It/flow execution stay local-only),
callers must pass the default protection policy (loopback, admin token, or
logged-in user; `apiscope.flow.allow-remote-access=true` is the explicit
opt-out for execute endpoints only), request headers pass an allowlist (`Authorization`, `Content-Type`,
`Accept`, custom `X-*`; `Cookie`, `Host`, forwarding and admin-token headers
are stripped), redirects are not followed, and timeouts plus a response-size
cap apply. A target 4xx/5xx still returns HTTP 200 with the target's code in
`status`; an unreachable/timed-out target returns 502 with `kind`
(`connection`/`timeout`). It does **not** require `apiscope.flow.enabled`.

**Generate mock data** (`POST /apiscope/api/testing/mock-data`, body
`{"httpMethod":"GET","path":"/api/users/{id}"}`) fills the form for you: the
configured LLM in the AI service (Ollama/OpenAI/Groq/Gemini) reads the
endpoint's params and request-body fields and invents realistic,
context-aware fake values (consistent names/emails, amounts, dates and IDs;
nested bodies generated in full). The reply is strictly validated (only
known fields, type-checked, complete, secret-looking fields always become
placeholders like `test-password-123`). Success answers
`{source: "llm", provider, message, values}`.

The LLM is the **only** generator — there is no fallback. Failures fill
nothing and answer `{error, kind}` in plain English: `503`
`llm-not-configured` when no LLM is configured or its API key is missing
(the message names what is missing and how to configure it), `503`
`ai-service-unavailable` when the AI service itself is down/disabled, `502`
`llm-error` when the LLM call fails, and `502` `llm-invalid` when the
reply is not complete, valid mock data. Unknown endpoints stay `404` and
rate limiting stays `429`. Generating mock data never sends the request;
you review and edit, then click Send. **Regenerate** asks the LLM again
for fresh values (no caching).
Scanned endpoints carry `requestBodyFields` and `responseFields` (field
name + type, nested for DTOs) in `GET /apiscope/api/endpoints`. Response
extraction unwraps `ResponseEntity<T>`, `Page<T>`/`Slice<T>` (the content
element), collections/arrays, `Optional<T>` and generic wrappers; a `Map`
response is documented as a map with no invented fields, and
void/String/primitive/enum responses have no fields. The Explorer's
Inputs & Outputs panel shows both sides, and chat context includes them.

### Sample App Endpoints (PaymentsController)

| Method | URL | Description |
|--------|-----|-------------|
| `GET` | `/api/v1/subscriptions/{id}` | Get subscription details by ID |
| `GET` | `/api/v1/accounts/{accountId}/subscriptions` | List all subscriptions for an account |
| `POST` | `/api/v1/subscriptions/{id}/terminate` | Terminate a subscription with refund type |
| `PUT` | `/api/v1/subscriptions/{id}/plan` | Upgrade or downgrade a subscription plan |
| `POST` | `/api/v1/billing/refund/calculate` | Calculate refund amount |
| `POST` | `/api/v1/payments/process` | Process a payment |
| `GET` | `/api/v1/accounts/{accountId}/payments` | Get paginated payment history |
| `POST` | `/api/v1/payments/refund` | Issue a manual refund |

---

## What's New

Recent work (see git history for details):

- **Embedded AI service (default)** — the starter JAR now bundles the
  Python AI service as a single zipapp and auto-starts it as a loopback
  child process (random token, free port, bounded restart, clean
  shutdown) when Python 3.11+ is present: add the dependency and AI
  works, nothing else to run. First run installs pinned Python
  dependencies once into a cache venv; warm starts reuse it.
  `apiscope.ai-service.mode=external|disabled` keeps the separate
  service (recommended for production) and off switches. The vector
  index is now SQLite + sqlite-vec (one `.db` file, WAL, atomic sync),
  FastAPI/Pydantic are gone (small ASGI app + uvicorn + httpx), and the
  Java→AI link gained a circuit breaker, bulkhead, idempotent retries,
  correlation IDs and metrics. Placeholder/dummy content was removed
  from the product UI and docs; the sample app deliberately keeps its
  seeded demo data (`data.sql`), demo endpoints and off-by-default
  security-demo credentials — that is the demo, stated as such.

- **Python AI service split** — all AI (LLM chat/RAG, embeddings, vector
  index, retrieval, model catalogues, runtime LLM settings, usage,
  mock data) moved out of the Java app into `apiscope-ai-service/`
  (Python 3.11+, small ASGI app + uvicorn + httpx, one provider file each incl. a
  dedicated Gemini module). Java keeps scanning/UI/Explorer/Testing/
  Flow/graphs and a thin AI-service client: **Spring AI and every
  provider SDK are gone from the Java dependency tree**, provider keys
  live only in the AI service, and `apiscope.llm.*` properties plus
  host `ChatModel`/`EmbeddingModel`/`VectorStore` support are removed
  (configure the AI service by environment, or from LLM Settings).
  The UI contract is unchanged. A down AI service degrades only AI
  features, with plain-English banners; recovery (including an AI
  service restarted with an empty index) needs no Java restart.
  Optional `docker-compose.yml` + AI-service `Dockerfile` added.

- **Hardening pass** — Java 21+ host requirement stated honestly,
  context-path-aware UI redirects, peer-token protection on the endpoints
  payload, loopback-only trace/graph reads, chat LLM failures as
  `502 {error, kind}`, automatic re-ingest
  when the embedding provider/model changes, and a sample app whose H2
  console is off by default and whose demo clients propagate downstream
  status/Location honestly.

- **Interactive Graph view** — service topology with animated live traffic,
  function-call flow graph, endpoint traffic charts/heatmap, bean
  dependency graph and database schema view; see
  [Interactive Graph](#interactive-graph).
- **Multi-service aggregated index** — `apiscope.peers` aggregates peer
  services' endpoints into one chat/Explorer, embedded in the AI service with
  service-labelled sources; see
  [Multi-Service Aggregation](#multi-service-aggregation).
- **Response schema extraction** — `responseFields` mirror request-body
  fields in the Explorer, endpoints API and chat context.
- **Protected by default** — mutating/costly endpoints require loopback,
  an admin token, or a logged-in user (see [Security](#security)).
- **Repo polish** — [CONTRIBUTING.md](CONTRIBUTING.md) with build/test
  commands, module map and code rules.

- **Multi-provider LLM** — Ollama, OpenAI, Groq and Google Gemini, one small
  provider file each in the AI service, selected with
  `APISCOPE_LLM_PROVIDER`; separate embedding provider (Groq chat pairs
  with Ollama embeddings by default).
  **View available models** asks the provider which models your key can use.
- **API Testing** — send real requests from the UI with LLM-generated mock
  data (LLM only, no fallback), through the same guarded execution path as
  the Flow Tracer.
- **Distributed tracing** — OpenTelemetry-compatible `traceparent`
  propagation across services, peer span collection, waterfall UI with
  service-to-service latency, failures and trace-ID search.
- **Better RAG retrieval** — hybrid vector + BM25 keyword search, metadata
  filtering, reranking, context-aware follow-ups, deduplication, source
  references on every answer, verified facts vs labelled assumptions.
- **New UI** — AI Chat / API Explorer / API Testing / Flow Tracer;
  ingestion/provider/index failures surface in the chat with a Reindex
  action instead of failing silently.
- **Security hardening** — default protection for mutating endpoints, CSP/security headers, same-origin CORS default,
  SSRF/metadata guards, header allowlists, input limits, rate limiting,
  XSS-safe rendering, no tokens in browser storage.
- **Scanner coverage** — all common controller styles for monoliths and
  microservices (see [Compatibility](#compatibility)); endpoint inputs and
  outputs (path/query/header/cookie params, request-body and response
  fields with constraints) are extracted automatically at startup and
  shown in the Explorer and used as LLM context.
- **42 audit bugs fixed** — startup ingestion, starter packaging, Flow
  SSRF, rate-limit spoofing, sample-app validation and more; CI green on
  GitHub Actions.

---

## LLM Providers

Providers are configured **in the AI service**, by environment variable
(or at runtime from LLM Settings below). The Java app holds no provider
configuration and no keys. Set `APISCOPE_LLM_PROVIDER` for the AI
service process:

| Provider | `APISCOPE_LLM_PROVIDER` | API key env var | Default chat model | Default embedding model | Notes |
|----------|------------------------|-----------------|--------------------|------------------------|-------|
| Ollama (local) | `ollama` | — (no key) | `llama3.2` | `nomic-embed-text` | Free, offline; requires `ollama serve` + pulled models (`OLLAMA_BASE_URL`, default `http://localhost:11434`) |
| OpenAI | `openai` | `OPENAI_API_KEY` | `gpt-4o-mini` | `text-embedding-3-small` | `OPENAI_BASE_URL` default `https://api.openai.com/v1` |
| Groq | `groq` | `GROQ_API_KEY` | `llama-3.3-70b-versatile` | — | **Groq has no embeddings API** — chat pairs with Ollama embeddings by default (see below). `GROQ_BASE_URL` default `https://api.groq.com/openai/v1` |
| Google Gemini | `gemini` | `GEMINI_API_KEY` | `gemini-4-hydrogen` | `gemini-embedding-001` | Dedicated module (`apiscope_ai/providers/gemini.py`): chat/streaming/embeddings over Google's OpenAI-compatible `v1beta/openai` base, model listing over native `v1beta/models`. Native REST via httpx — the `google-genai` SDK is deliberately not used: REST covers chat, streaming, embeddings, usage and catalogues, and stays lighter. `GEMINI_BASE_URL` overrides the base |

Unset provider = AI not configured: the Java app and UI still work, and
chat/settings say so in plain English. There is no host-bean fallback.

### Examples

Groq chat + Ollama embeddings (default pairing, since Groq has no embeddings):

```bash
export GROQ_API_KEY=...
APISCOPE_LLM_PROVIDER=groq .venv/bin/python -m apiscope_ai
# keep `ollama serve` running for embeddings
```

Gemini for both chat and embeddings:

```bash
export GEMINI_API_KEY=...
APISCOPE_LLM_PROVIDER=gemini .venv/bin/python -m apiscope_ai
```

Mix and match — the embedding provider is independent of chat:

```bash
export GROQ_API_KEY=... GEMINI_API_KEY=...
APISCOPE_LLM_PROVIDER=groq APISCOPE_LLM_EMBEDDING_PROVIDER=gemini \
  .venv/bin/python -m apiscope_ai
```

### Behaviour notes

- **Missing/invalid key or provider** never crashes anything: that side
  is simply not configured, and `GET /apiscope/api/status` shows
  `configured: false` with the selected provider/model and
  `apiKeyRequired`/`apiKeyConfigured` flags; the settings dialog shows
  the plain-English problem. Keys are never logged, persisted or
  returned by any endpoint.
- Changing the embedding provider/model changes the vector space: the
  AI service's persisted store marker records the embedding
  provider/model, and a mismatch (or a missing marker) quarantines the
  store and re-embeds the retained documents automatically. You can
  also force it any time with `POST /apiscope/api/admin/reindex`.
  While a reindex runs — or after it fails — a previously indexed set
  keeps serving chat (the UI banner says answers may be incomplete);
  chat is blocked with `503 index-not-ready` only when nothing is
  indexed yet.
- Provider HTTP calls carry explicit timeouts:
  `APISCOPE_LLM_TIMEOUT_SECONDS` (default 180) in the AI service; a hung
  provider surfaces as a `502 llm-error` chat answer instead of blocking
  forever. Java-side waits are bounded by
  `apiscope.ai-service.read-timeout-seconds` /
  `stream-timeout-seconds` (`504 ai-service-timeout`).

### Which models can my API key use?

Model names change as providers evolve, so APIScope can ask the provider
directly (through the AI service). In the UI, **View available models**
(AI Chat header) lists every model your configured key can use — display
name, exact model id with a copy button, chat/embedding capability, token
limits where the provider reports them, and a marker on the model you
are currently configured with. Copy an id into
`APISCOPE_LLM_CHAT_MODEL` / `APISCOPE_LLM_EMBEDDING_MODEL` — or skip
environment edits entirely and use LLM Settings below.

The same data is available as an API:

```
GET /apiscope/api/llm/models?provider=gemini
```

`provider` is `ollama`, `openai`, `groq` or `gemini` and defaults to the
configured chat provider. The provider does not have to be selected — with
only `GEMINI_API_KEY` set in the AI service, `?provider=gemini` already
works, which makes it easy to sanity-check model names before switching.
Gemini is queried via Google's native `GET /v1beta/models` API (key in
the `x-goog-api-key` header, all pages merged) for the richest details;
OpenAI/Groq use their OpenAI-compatible `GET /models`, Ollama uses
`GET /api/tags`. The response is
`{provider, configuredChatModel, configuredEmbeddingModel, models[]}`
with each model carrying `id`, `displayName`, `description`,
`inputTokenLimit`, `outputTokenLimit`, `supportedMethods`, `chat`,
`embedding`, `configuredChat`, `configuredEmbedding`, sorted chat-capable
first. The endpoint is rate-limited (each call spends a request against
your key); the key itself is never returned. Failures answer
`{error, kind}` in plain English: `503 llm-not-configured` (no
provider/key — the message names the env var to set), `502
llm-key-rejected`, `502 llm-unreachable`, `502 llm-error`, and
`503 ai-service-unavailable` when the AI service itself is down.

### Configure from the frontend (LLM Settings)

The gear icon in the sidebar (or the top bar on small screens) opens
**LLM Settings**: separate **Chat** and **Embeddings** sections, each with
a provider dropdown, a model field, a masked API-key field, **Fetch
models**, **Save** and **Clear**. This is the quickest way to try Gemini:
pick Gemini, paste your key, fetch the models your key can use, click one
to fill the model field, and Save — no restart, no environment edit.

- **Runtime only, in the AI service's memory**: settings apply
  immediately there and override its environment (`source: "runtime"`
  vs `"environment"`/`"none"` in the config API). They are never written
  to disk, never logged, and never returned to the frontend (only "key
  set / not set"). Java only forwards them in the protected request
  body. Restarting the AI service clears them; **Clear** reverts that
  side to the environment configuration at once.
- **Chat and embeddings are independent**: changing chat never touches
  embeddings. Changing embeddings triggers a background reindex in the
  AI service (the vector identity changed); the chat view shows the
  index state while it runs.
- **Fetch models** uses the key currently typed in the form (even before
  saving) or the already-configured key. The entered key is sent once to
  the protected backend endpoint and forwarded to the AI service — never
  in a URL, never stored.
- **Usage**: the dialog shows in-memory usage per provider + model +
  capability (chat/embedding) — requests, errors, last used, and prompt/
  completion/total tokens **only where the provider reports them**
  (otherwise "unavailable"; numbers are never estimated). Covers chat
  (including streaming), mock-data generation and embedding calls. Reset
  is protected; counters clear when the AI service restarts.
- **Protection**: saving/clearing config, fetching models with an entered
  key, and resetting usage require loopback, the admin token, or a
  logged-in user — the same policy as reindex. The dialog prompts for the
  admin token on `403`. Use HTTPS before entering a key from anywhere
  beyond your own machine. Disable the whole feature with
  `APISCOPE_LLM_RUNTIME_CONFIG_ENABLED=false` in the AI service.

---


- **Cross-site POST protection:** POSTs under `/apiscope/api/**` with a
  cross-site `Origin` or `Sec-Fetch-Site: cross-site|same-site` are
  rejected (403 `cross-site-request`), so a malicious website cannot
  drive a locally running APIScope through your browser. Same-origin UI,
  headerless non-browser clients, CORS-allowlisted dev origins, and
  requests carrying a valid admin token are allowed. Behind a reverse
  proxy that rewrites origins, allowlist the UI origin in
  `apiscope.cors.allowed-origins` or use the admin token.
- **Execute endpoints cannot target APIScope itself:** Flow Tracer and
  API Testing execute reject `/apiscope/**` and `/actuator/**` targets
  (including encoded/dot-segment forms), so loopback trust cannot be
  borrowed through an inner request.
- **Embedded child environment:** the Python child receives an allowlist
  environment (OS basics, TLS/proxy variables, `APISCOPE_*`, and provider
  key variables such as `GEMINI_API_KEY`); other host secrets are not
  inherited, and pip/venv setup gets a smaller set without provider keys.

## Configuration Reference

### Java starter (`apiscope.*` properties)

Numeric properties carry validated ranges: a value outside its range
fails startup with a clear message instead of silently doing the wrong
thing (a few non-positive values normalize back to the default, and a
"max delay" below its "initial delay" is raised to match it). The
`apiscope.flow.*` / `apiscope.testing.*` timeout and size values are
the exception: they are silently clamped to the ranges noted in their
rows.

| Property | Default | Description |
|----------|---------|-------------|
| `apiscope.enabled` | `true` | Enable/disable APIScope entirely — chat, Explorer, API Testing, Flow Tracer, tracing and Graph all turn off |
| `apiscope.ai-service.enabled` | `true` | `false` turns every AI feature off (chat, mock data, models, settings, usage, reindex/document sync) while scanning, Explorer, API Testing execute, Flow, tracing and graphs keep working |
| `apiscope.ai-service.mode` | `embedded` | `embedded` = Java auto-starts the bundled Python AI service (Python 3.11+ required); `external` = use `base-url` + `token`; `disabled` = AI features off. Unset mode with a non-default `base-url` or a token infers `external` for migration |
| `apiscope.ai-service.base-url` | `http://127.0.0.1:8765` | External mode only: base URL of the Python AI service (internal API under `/internal/v1`) |
| `apiscope.ai-service.embedded.lazy` | `false` | `true` starts the embedded service on first AI use instead of asynchronously at boot |
| `apiscope.ai-service.embedded.cache-dir` | per-OS user cache | Where the extracted bundle, dependency venv and index data live |
| `apiscope.ai-service.embedded.python-executable` | *(auto-detect)* | Python 3.11+ executable override (otherwise `python3`/`python`, `py -3` on Windows) |
| `apiscope.ai-service.embedded.port` | `0` (free port) | Fixed loopback port for the embedded child |
| `apiscope.ai-service.embedded.install-dependencies` | `true` | One-time pip install of pinned dependencies into the cached venv; `false` for pre-provisioned Python environments |
| `apiscope.ai-service.embedded.startup-timeout-seconds` | `600` | Embedded startup deadline (first run includes dependency install) |
| `apiscope.ai-service.embedded.health-poll-initial-millis` | `50` | First health-check poll delay while the embedded child starts (validated 5–5000; doubles up to the max below) |
| `apiscope.ai-service.embedded.health-poll-max-millis` | `1000` | Health-check poll delay cap during embedded startup (validated 10–60000; raised to the initial delay if set lower) |
| `apiscope.ai-service.embedded.restart-max-attempts` | `3` | Bounded child restarts with exponential backoff + jitter after unexpected exit (validated 0–100; `0` = never restart) |
| `apiscope.ai-service.embedded.restart-initial-delay-seconds` | `1` | First restart delay after unexpected child exit (validated 0–3600; doubles each attempt) |
| `apiscope.ai-service.embedded.restart-max-delay-seconds` | `30` | Restart-delay cap (validated 0–86400; raised to the initial delay if set lower) |
| `apiscope.ai-service.embedded.shutdown-timeout-seconds` | `5` | Graceful child stop wait before force-kill |
| `apiscope.ai-service.embedded.health-probe-timeout-seconds` | `2` | Per-probe timeout while waiting for the embedded child (authenticated probe) |
| `apiscope.ai-service.embedded.restart-stable-reset-seconds` | `60` | Stable READY time that earns a fresh child-restart budget |
| `apiscope.ai-service.embedded.file-lock-timeout-seconds` | `300` | Max wait for extraction/venv cache file lock |
| `apiscope.ai-service.embedded.max-log-lines-per-second` | `100` | Child log forwarding rate limit (dropped lines summarised) |
| `apiscope.ai-service.embedded.max-log-line-length` | `2000` | Embedded child log lines are truncated to this many characters (and secret-redacted) before reaching the application log (validated 100–100000) |
| `apiscope.ai-service.resilience.circuit-breaker-enabled` | `true` | Fail fast while the AI service is down instead of queueing calls into timeouts |
| `apiscope.ai-service.resilience.circuit-breaker-failure-threshold` | `5` | Consecutive AI-service failures that open the circuit breaker (validated 1–10000) |
| `apiscope.ai-service.resilience.circuit-breaker-open-seconds` | `30` | How long the breaker stays open before a half-open probe call is allowed through (validated 1–86400) |
| `apiscope.ai-service.resilience.retry-max-attempts` | `2` | Retries with backoff + jitter for idempotent calls only (GETs, document sync); chat/mock/settings never retry |
| `apiscope.ai-service.resilience.retry-initial-delay-millis` | `200` | First retry delay for idempotent AI-service calls (validated 0–60000; doubles each attempt, with jitter) |
| `apiscope.ai-service.resilience.retry-max-delay-millis` | `2000` | Retry-delay cap (validated 0–300000; raised to the initial delay if set lower) |
| `apiscope.ai-service.resilience.max-concurrent-calls` | `32` | Bulkhead: max concurrent Java→AI calls, so AI proxying cannot starve host request threads |
| `apiscope.ai-service.resilience.bulkhead-wait-seconds` | `5` | How long a call beyond `max-concurrent-calls` waits for a slot before failing plainly (validated 0–3600; `0` = fail immediately) |
| `apiscope.ai-service.max-response-kb` | `4096` | Cap on non-streaming AI-service response bodies read into memory |
| `apiscope.ai-service.max-stream-response-kb` | `16384` | Cap on total streaming-chat response bytes (per-line cap applies too) |
| `apiscope.ai-service.sync-max-documents` | `10000` | Document-sync pre-check: maximum documents per sync |
| `apiscope.ai-service.sync-max-document-text-chars` | `100000` | Document-sync pre-check: maximum characters per document text |
| `apiscope.ai-service.token` | *(unset)* | Shared secret sent as `X-APIScope-AI-Token` on every AI-service call; set the same value as `APISCOPE_AI_TOKEN` in the AI service. Never logged/returned |
| `apiscope.ai-service.connect-timeout-seconds` | `2` | Connect timeout for AI-service calls |
| `apiscope.ai-service.read-timeout-seconds` | `120` | Read timeout for AI-service calls (chat, mock data, models, settings) |
| `apiscope.ai-service.stream-timeout-seconds` | `300` | Streaming chat timeout / SSE emitter lifetime |
| `apiscope.ai-service.status-timeout-seconds` | `2` | Index-status call timeout (keeps `/status` cheap when the service is down) |
| `apiscope.ai-service.status-cache-seconds` | `5` | How long the index snapshot is cached for `/status` polling (`0` = no cache) |
| `apiscope.ai-service.sync-retry-initial-delay-seconds` | `5` | First document-sync retry delay when the AI service is down (doubles each attempt) |
| `apiscope.ai-service.sync-retry-max-delay-seconds` | `60` | Retry-delay cap; also the reconciliation interval that re-syncs documents if the AI service restarted with an empty index |
| `apiscope.ai-service.sync-retry-max-attempts` | `0` | Max sync attempts (`0` = keep retrying until the service answers, so recovery needs no Java restart) |
| `apiscope.admin-token` | *(unset)* | Shared secret for protected endpoints: non-loopback callers may send a matching `X-ApiScope-Admin-Token` header (constant-time compared; never logged/returned) |
| `apiscope.peers` | *(empty)* | Shared peer list for aggregation **and** tracing: optionally labelled base URLs (`billing=http://billing:8080`), comma-separated. Wins over `apiscope.tracing.peers` when set |
| `apiscope.peer-token` | *(unset)* | Shared peer token sent as `X-ApiScope-Peer-Token` for aggregation + span collection. Wins over `apiscope.tracing.peer-token` when set |
| `apiscope.index.peer-refresh-seconds` | `300` | How often peer endpoints are re-fetched for the aggregated index; `0` disables periodic refresh (startup + reindex still refresh) |
| `apiscope.index.peer-timeout-seconds` | `5` | Per-peer endpoint fetch timeout |
| `apiscope.index.peer-max-response-kb` | `1024` | Per-peer endpoint payload size cap |
| `apiscope.index.peer-fetch-deadline-seconds` | `0` | Overall parallel peer-fetch deadline (`0` = per-peer timeout); truncated peers flagged `peers[].truncated` in status |
| `apiscope.security.max-request-body-kb` | `4096` | Request-body cap for POST/PUT/PATCH under `/apiscope/api/**` (413 `payload-too-large` beyond it; host paths untouched) |
| `apiscope.ui.root-redirect-enabled` | `true` | `false` stops APIScope registering the `/` → `/apiscope/` redirect (for hosts with their own root mapping) |
| `apiscope.security.allow-remote-admin` || `apiscope.security.allow-remote-admin` | `false` | Explicit opt-out: allow non-loopback reindex + mock-data generation without token/login. Does **not** unprotect execute endpoints |
| `apiscope.rate-limit.enabled` | `true` | Per-IP rate limiting across the APIScope API (chat + stream, reindex, mock-data, execute, models list, flow/trace reads). Exempt: `status`, `endpoints`, `endpoint-metrics` and `graph/*` polls |
| `apiscope.rate-limit.requests-per-minute` | `20` | Rate limit budget per IP |
| `apiscope.rate-limit.trusted-proxies` | *(empty)* | Exact proxy IPs whose `X-Forwarded-For` may be trusted; empty = never trust it |
| `apiscope.rate-limit.max-buckets` | `10000` | Maximum per-IP rate-limit buckets retained |
| `apiscope.cors.allowed-origins` | *(empty = same-origin only)* | Explicit CORS allowlist for `/apiscope/api/**`; set e.g. `http://localhost:5173` only when running the UI dev server separately. Never a wildcard, never with credentials |
| `apiscope.flow.enabled` | `false` | Enable the Flow Tracer |
| `apiscope.tracing.enabled` | `false` | Enable distributed tracing (W3C trace context, spans, peer collection) |
| `apiscope.tracing.service-name` | `spring.application.name` | Service name shown on spans |
| `apiscope.tracing.peers` | *(empty)* | Legacy/fallback peer list — honoured only when shared `apiscope.peers` is empty |
| `apiscope.tracing.peer-token` | *(unset)* | Legacy/fallback peer token — honoured only when shared `apiscope.peer-token` is unset |
| `apiscope.tracing.sampling-ratio` | `1.0` | Fraction of locally started traces sampled (deterministic per trace ID). Values outside 0–1 are rejected at startup |
| `apiscope.tracing.max-spans` | `10000` | In-memory span retention cap (oldest evicted) |
| `apiscope.tracing.peer-timeout-seconds` | `2` | Per-peer span fetch timeout |
| `apiscope.flow.allow-remote-access` | `false` | Explicit opt-out for **execute endpoints only**: allow non-loopback Flow Tracer + API Testing execute without token/login. Does **not** unprotect reindex/mock-data, and trace/graph/SSE reads stay loopback-only regardless. Only enable behind your own authentication |
| `apiscope.graph.enabled` | `true` | Interactive Graph view + `/apiscope/api/graph/*` endpoints; `false` removes them and stops traffic recording |
| `apiscope.graph.topology-window-minutes` | `60` | Default topology/traffic time window |
| `apiscope.graph.topology-window-options-minutes` | `5,15,60,360` | Window choices offered in the Graph UI |
| `apiscope.graph.refresh-seconds` | `5` | Graph live-refresh interval (paused while the tab is hidden) |
| `apiscope.graph.max-nodes` | `200` | Topology/database node cap (busiest kept, `truncated` flag set) |
| `apiscope.graph.traffic-bucket-seconds` | `10` | Traffic time-series bucket size |
| `apiscope.graph.traffic-retention-buckets` | `180` | Traffic buckets kept per endpoint (oldest dropped) |
| `apiscope.graph.traffic-max-endpoints` | `500` | Endpoints tracked for traffic |
| `apiscope.graph.traffic-max-samples-per-bucket` | `128` | Latency samples retained per traffic bucket |
| `apiscope.graph.traffic-max-total-buckets` | `25000` | Total traffic buckets across endpoints (memory budget) |
| `apiscope.graph.traffic-max-total-samples` | `250000` | Total latency samples across buckets (memory budget) |
| `apiscope.graph.max-beans` | `300` | Bean-graph node cap |
| `apiscope.graph.recent-traces-limit` | `20` | Traces returned per node/edge click |
| `apiscope.graph.record-all-requests` | `true` | With tracing on, record server spans for ordinary traffic too (sampling applies) so Topology has data; `false` restores header-only tracing |
| `apiscope.testing.connect-timeout-seconds` | `5` | API Testing execute connect timeout (clamped to 1–30) |
| `apiscope.testing.read-timeout-seconds` | `30` | API Testing execute read timeout (clamped to 1–300) |
| `apiscope.testing.max-request-body-chars` | `100000` | API Testing execute request-body cap (clamped to 1000–1000000) |
| `apiscope.testing.max-response-kb` | `256` | API Testing execute response-body cap (clamped to 1–8192) |
| `apiscope.testing.execution-timeout-seconds` | `60` | Overall API Testing execute deadline, on top of the connect/read timeouts (clamped to 1–300) |
| `apiscope.flow.connect-timeout-seconds` | `5` | Flow Tracer connect timeout (clamped to 1–30) |
| `apiscope.flow.read-timeout-seconds` | `45` | Flow Tracer read timeout (clamped to 1–55) |
| `apiscope.flow.execution-timeout-seconds` | `50` | Overall Flow Tracer execution deadline, on top of the connect/read timeouts (clamped to 1–55) |

### Python AI service (environment variables)

Full list with comments in
[`apiscope-ai-service/.env.example`](apiscope-ai-service/.env.example);
see also [`apiscope-ai-service/README.md`](apiscope-ai-service/README.md).

| Variable | Default | Description |
|----------|---------|-------------|
| `APISCOPE_AI_HOST` / `APISCOPE_AI_PORT` | `127.0.0.1` / `8765` | Bind address (loopback by default — keep it that way, or set a token) |
| `APISCOPE_AI_TOKEN` | *(unset)* | Shared secret; when set, every `/internal/v1/*` request needs header `X-APIScope-AI-Token` (constant-time compared). `GET /health` stays unauthenticated and minimal |
| `APISCOPE_LLM_PROVIDER` | *(unset = AI not configured)* | Chat provider: `ollama`, `openai`, `groq` or `gemini` |
| `APISCOPE_LLM_EMBEDDING_PROVIDER` | chat provider (Groq → `ollama`) | Embedding provider: `ollama`, `openai` or `gemini` (Groq has no embeddings) |
| `APISCOPE_LLM_CHAT_MODEL` / `APISCOPE_LLM_EMBEDDING_MODEL` | per provider (see table) | Model overrides |
| `APISCOPE_LLM_API_KEY` / `APISCOPE_LLM_EMBEDDING_API_KEY` | provider env var | Generic keys for the selected provider(s) |
| `APISCOPE_LLM_BASE_URL` / `APISCOPE_LLM_EMBEDDING_BASE_URL` | per provider | Generic base-URL overrides |
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Ollama endpoint (no key) |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` | — / `https://api.openai.com/v1` | OpenAI |
| `GROQ_API_KEY` / `GROQ_BASE_URL` | — / `https://api.groq.com/openai/v1` | Groq (chat only) |
| `GEMINI_API_KEY` / `GEMINI_BASE_URL` | — / `https://generativelanguage.googleapis.com/v1beta/openai/` | Gemini |
| `APISCOPE_SQLITE_VEC_PATH` | `./apiscope-vector-store.db` | SQLite + sqlite-vec index database file (WAL mode). Backup = copy the file while stopped. Legacy `APISCOPE_VECTOR_STORE_PATH` is still honoured |
| `APISCOPE_TOP_K` | `5` | Documents retrieved per chat question (1–50) |
| `APISCOPE_RETRIEVAL_CANDIDATE_POOL_SIZE` | `20` | Hybrid-search candidates gathered before reranking |
| `APISCOPE_RETRIEVAL_MIN_SCORE` | `0.15` | Minimum reranked score (0–1); below it chat answers "not found in the scanned APIs" |
| `APISCOPE_SYSTEM_PROMPT` | built-in prompt | Custom chat system prompt. Must contain the `{context}` placeholder; a prompt without it is ignored (with a warning) and the built-in prompt is used |
| `APISCOPE_LLM_TIMEOUT_SECONDS` | `180` | Provider call timeout (connect capped at 10s) |
| `APISCOPE_LLM_MODELS_TIMEOUT_SECONDS` | `10` | List-models timeout (whole Gemini pagination) |
| `APISCOPE_LLM_MODELS_PAGE_SIZE` | `100` | Gemini catalogue page size (max 1000) |
| `APISCOPE_LLM_RUNTIME_CONFIG_ENABLED` | `true` | Allow configuring provider/model/key at runtime from LLM Settings (AI-service memory only) |
| `APISCOPE_LLM_USAGE_MAX_ENTRIES` | `100` | Cap on tracked provider/model/capability usage combinations (overflow folds into an `other` row) |

Removed in the split: every `apiscope.llm.*` property, `apiscope.top-k`,
`apiscope.vector-store-path`, `apiscope.system-prompt`,
`apiscope.retrieval.*` and all `spring.ai.*` settings — their equivalents
are the AI-service environment variables above. Host Spring AI beans
(`ChatModel` / `EmbeddingModel` / `VectorStore`) are no longer consulted.

## Compatibility

- **Spring Boot 3.x on Java 21+** (jakarta namespace) with Spring MVC
  (servlet) is the supported target. The starter is compiled to Java 21
  bytecode and the Flow Tracer runs executions on virtual threads, so a
  Java 17 host cannot load it. The sample app and starter are built and
  tested against Boot 3.5. The AI service needs Python 3.11+ and has no
  Java/Spring dependency; the Java side has no AI dependency.
- **Boot 2.x (javax) is not supported** — APIScope uses jakarta APIs.
- **WebFlux is not supported**: APIScope activates only in servlet web
  applications, so annotation controllers and `RouterFunction` endpoints
  in a WebFlux app are not scanned and the UI/API do not start. The host
  app itself is unaffected.
- Controller styles covered: `@RestController`, `@Controller` +
  `@ResponseBody` (class or method), composed/meta-annotations, mappings
  inherited from base classes/interfaces, multiple paths/methods,
  class-level prefixes, regex path variables, header/cookie/query/path
  params, `@RequestBody`/`@ModelAttribute`/`@RequestPart`/multipart,
  generic wrappers (`ResponseEntity<T>`, `Page<T>`, `ApiResponse<T>`,
  `Optional<T>`), records/enums/nested DTOs with validation constraints
  and `@JsonProperty` names, `consumes`/`produces`, `@Deprecated`, and
  security annotations (`@PreAuthorize`/`@Secured`/`@RolesAllowed` →
  `authRequired`, read reflectively with no Spring Security dependency).
  OpenAPI `@Operation` descriptions are used when present. Response DTO
  fields are extracted the same way (unwrapping `ResponseEntity<T>`,
  `Page<T>`/`Slice<T>`, collections, `Optional<T>`, generic wrappers;
  depth-limited and recursion-safe).
- `endpoint.path` includes `server.servlet.context-path` when set.
  Actuator, Spring error and APIScope's own endpoints are excluded.
  With no controllers (or a non-web app) APIScope reports a clear
  no-endpoints/`empty` status instead of failing.

## Distributed tracing

With `apiscope.tracing.enabled=true` in each service, the Flow Tracer
extends across services (Payment → User → Billing → Database):

- **W3C Trace Context**: inbound `traceparent`/`tracestate` are continued
  (invalid headers start a new trace, never an error); outbound
  RestTemplate/RestClient/WebClient/Feign calls during a traced request propagate
  `traceparent` automatically when those libraries are present. Flow
  Tracer executions use W3C trace IDs, so the live SSE view and the
  distributed view share one ID.
- **Spans**: server (inbound), client (outbound), db (captured SQL,
  literals sanitized to `?`), and internal method spans (when the Flow
  Tracer aspect is enabled). Attributes follow OpenTelemetry semantic
  conventions (`http.request.method`, `http.route`,
  `http.response.status_code`, `db.system`, `db.statement`, `error.type`);
  auth headers/secrets/SQL literals are never recorded. Service name is
  `apiscope.tracing.service-name` or `spring.application.name`.
- **Collection**: `GET /apiscope/api/flow/traces/{traceId}` merges local
  spans with peers listed in shared `apiscope.peers` (legacy
  `apiscope.tracing.peers` still honoured as fallback; each peer serves
  `GET /apiscope/api/flow/spans/{traceId}`), deduplicated by spanId and
  sorted by start. A down/slow peer yields `partial: true` with
  `missingPeers` named — you still see what was collected. Both endpoints
  are loopback-guarded; set shared `apiscope.peer-token` (legacy
  `apiscope.tracing.peer-token` honoured) so peers must present
  `X-ApiScope-Peer-Token` (constant-time compared).
- **Limits, honestly**: this is OpenTelemetry-*compatible* context
  propagation plus APIScope-native collection for development — not an
  OpenTelemetry Collector/backend replacement. Spans live in a bounded
  in-memory store (`apiscope.tracing.max-spans`, oldest evicted, lost on
  restart), sampling is head-based (`apiscope.tracing.sampling-ratio`),
  and there is no OTLP export yet (deferred: it needs an optional OTel SDK
  bridge; the span model already follows OTel conventions so one can be
  added without changing the wire shape). Status reports
  `tracing: {enabled, serviceName, peerCount}` (never peer URLs/token).

## Interactive Graph

The **Graph** tab turns data APIScope already retains into clickable,
live diagrams (custom SVG; `d3-force` is used only to lay out nodes).
Drag nodes, zoom/pan, search, and click anything — every node and edge
fetches its detail from the backend. Selecting a node highlights its
upstream + downstream path and dims the rest; a list view is available
for keyboard/screen-reader access. Every sub-tab (Topology, Request
Flow, Traffic, Beans, Database) has a **Full screen** button that expands
the graph area to the whole screen — detail panels stay available beside
it, and selection/zoom/search state is kept when you exit (button or
`Esc`).

- **Topology** — services (local + configured peers) and databases as
  nodes, calls as edges (thickness = request volume, label = average
  latency, animated dots while traffic is recent), aggregated from
  retained trace spans over a selectable window. Error/latency **heat
  modes** recolour the graph. Click a service for its operations and
  recent traces (merged with peer health + endpoint counts), click an
  edge for the traces that travelled it (click through to the waterfall),
  or expand a service into its endpoint sub-nodes. Needs
  `apiscope.tracing.enabled=true` (ordinary traffic is spanned too while
  `apiscope.graph.record-all-requests=true`, the default; sampling still
  applies); topology reads keep the loopback guard
  used for trace data. Client spans record the peer label
  (`peer.service`) when the call target matches a configured
  `apiscope.peers` entry — peer URLs are never exposed.
- **Request Flow** — run an endpoint (bearer token supported, held in
  memory only) and watch the function-call graph light up live:
  controller → service → repository → SQL. Click any function for its
  inputs, outputs, timing and SQL; scrub the replay slider to step
  through the execution. Uses the Flow Tracer stream
  (`apiscope.flow.enabled=true`).
- **Traffic** — per-endpoint request/error/latency time series recorded
  in bounded in-memory buckets (`apiscope.graph.traffic-*`), shown as a
  busiest-endpoints heatmap plus a per-endpoint chart. APIScope's own
  and Actuator paths are not recorded.
- **Beans** — the Spring bean dependency graph (application beans only,
  coloured by controller/service/repository/component layer), from bean
  definitions plus constructor/field/setter type matching. Click a bean
  for its dependencies, dependents and the endpoints it serves.
- **Database** — JPA tables, columns (type, primary key, nullable,
  unique, length) and relations from the metamodel, read reflectively
  (no JPA dependency added). Endpoints linked to a table are **inferred**
  (repository → entity, then bean-graph paths to controllers) and
  labelled as such. Without JPA the view explains that instead of
  failing.

Exposure: topology/node/edge-trace reads keep the loopback guard used
for trace data, while beans/database/traffic reads are remotely readable
and rate-limit exempt like status/endpoints (see [Security](#security)).

Honest limits: graphs show what is retained in memory — spans
(`apiscope.tracing.max-spans`) and traffic buckets age out and are lost
on restart; this is a live developer view, not a metrics database.
Caps (`apiscope.graph.max-nodes`, `max-beans`, traffic limits) set a
`truncated` flag rather than failing, and bean/database graphs are
computed once and cached (restart to pick up new beans/entities).
Disable everything with `apiscope.graph.enabled=false`.

## Multi-Service Aggregation

One APIScope instance can aggregate endpoint documents from peer services,
so chat and the Explorer cover Payment + User + Billing from one UI —
with or without distributed tracing enabled:

```properties
# In the aggregating service (peers just need APIScope themselves):
apiscope.peers=billing=http://billing:8080,user=http://user:8080
apiscope.peer-token=${APISCOPE_PEER_TOKEN:}   # optional, sent to peers
```

- **Shared peer config**: `apiscope.peers` / `apiscope.peer-token` are used
  by both aggregation and tracing. Legacy `apiscope.tracing.peers` /
  `apiscope.tracing.peer-token` still work as fallback; the shared
  property wins when both are set. With no peers configured there is zero
  behaviour change.
- **Fetch + embedding in the AI service**: each peer's
  `GET /apiscope/api/endpoints` payload is fetched by the aggregating
  Java app (http/https only, redirects not followed, timeout and size
  cap from `apiscope.index.*`, peer-token header when configured; with a
  peer token set, that endpoint answers `403` to remote callers without
  the peer/admin token or a login), turned into documents, and synced to
  the aggregating app's AI service, which embeds them with its embedding
  model — peer vectors are never imported, so everything lives in one
  consistent vector space. Peers do not need their own AI service for
  aggregation (set `apiscope.ai-service.enabled=false` there if they
  have none).
  Peers are operator-configured URLs: only point this at services you
  trust, exactly as you would a service-discovery entry.
- **Service identity**: every document carries its service in metadata,
  in the embedded text (`Service:` line) and in the dedupe signature, so
  the same method+path from two services never collapses. Explorer gets a
  service filter and service grouping; chat source chips show the service.
  Peer endpoints can be browsed, chatted about and mock-generated, but
  Send/Try It/flow execution stay local-only (they would call this app,
  not the peer).
- **Refresh lifecycle**: peers are fetched asynchronously at startup
  (boot is never blocked), on admin reindex, and periodically
  (`apiscope.index.peer-refresh-seconds`, default 300; `0` disables the
  periodic refresh). A down/slow peer keeps its last-known documents and
  is marked `stale` in status; a peer that was never reachable contributes
  no documents and shows `unreachable`. Removing a peer from config and
  reindexing removes its documents.
- **Status**: `GET /apiscope/api/status` reports per-peer
  `{label, state, endpointCount, lastFetchedAt}` plus the aggregated
  endpoint count — labels/counts/states only, never peer URLs or the token.
- **Upgrade note**: documents gained `Service:` and `Response Fields:`
  lines, which changes document fingerprints — expect **one re-embed** of
  the index after upgrading (automatic; no action needed).

## How chat retrieval works

Chat retrieval runs in the AI service and uses **hybrid retrieval**: BM25 keyword scoring over endpoint metadata
(path segments, method, controller/package, parameter and body-field names,
description) plus vector similarity, fused with reciprocal rank fusion
(ranks are comparable even though BM25 and embedding scores are not), then
reranked with metadata signals from your question (method/path/controller
mentions, exact parameter names). Exact path/parameter hits outrank vague
semantic matches. The best `APISCOPE_TOP_K` endpoints become the LLM
context and are returned as `sources` (and as the first SSE `sources`
event when streaming). Below `APISCOPE_RETRIEVAL_MIN_SCORE`, chat answers
that nothing relevant was found in the scanned APIs instead of guessing;
anything the LLM adds beyond the retrieved docs must be labelled
`Assumption:`. Optional `history` in the chat request expands follow-up
questions with endpoints cited in recent turns. Duplicate method+path
endpoints all appear in the Explorer; indexing collapses near-identical
documents and retrieval spends one context slot per method+path **per
service**, and sources carry `serviceName` when aggregation is on.

## Security

APIScope is a developer tool embedded in your app — treat `/apiscope/**`
like an admin surface:

- **Mutating/costly endpoints are protected by default**: admin reindex,
  mock-data generation, API Testing execute and Flow Tracer execute each
  require **one of** — a loopback caller, a valid
  `X-ApiScope-Admin-Token` header (when `apiscope.admin-token` is set), or
  an authenticated Spring Security user (detected reflectively; no Spring
  Security dependency, anonymous does not count). Denials answer `403`
  with a plain-English explanation and the fix. Local development is
  unchanged: from localhost everything just works.
- **Scoped opt-outs, never silent**: `apiscope.flow.allow-remote-access=true`
  allows remote *execute* endpoints only (it does not unprotect reindex or
  mock-data); `apiscope.security.allow-remote-admin=true` allows remote
  *reindex + mock-data* only. Neither opt-out opens the trace/graph/SSE
  reads below. Enable either only behind your own authentication; a
  startup warning fires when remote admin/execute is allowed without an
  admin token.
- **Read exposure, explicitly**: `status`, `endpoint-metrics` and the
  Graph **beans / database / traffic** reads are readable by remote
  callers and exempt from rate limiting (the UI polls them; they are
  served from cached graphs and in-memory buckets). The models list is
  readable remotely too, but it is **not** rate-limit exempt — each
  call spends a request against your provider key (see below). That means a
  remote caller can see your bean names/layers, table/column names and
  per-endpoint traffic — the same posture as the endpoint list itself, so
  treat network access to `/apiscope/**` accordingly. `GET
  /apiscope/api/endpoints` is the exception once a peer token is
  configured: remote callers without the peer/admin token or a login get
  `403`, so aggregated peer payloads are not world-readable.
- **Trace reads stay loopback-only**: the Flow SSE stream, merged trace
  and span collection, and Graph topology/node/edge-trace reads require a
  loopback caller (trusted proxies honoured, fail closed) plus the peer
  token where configured. `allow-remote-access` never opens them.
- **Chat and the models list spend your LLM budget**: both are readable
  remotely by design (the UI needs them), both are rate-limited per IP,
  and mock-data generation additionally requires the protection check
  above. If that spend matters, put `/apiscope/**` behind your own
  authentication or network controls.
- **Metrics warm-up** (Explorer) calls your endpoints for real from the
  browser after a confirmation: DELETE endpoints are never called, at
  most a small fixed number run concurrently, and it can be cancelled.
- **Execute targets are always your own app** (SSRF-safe URL building;
  cloud-metadata and private-range targets cannot be reached, redirects
  are not followed, headers pass an allowlist). Behind a same-host
  reverse proxy every caller looks like loopback, so the proxy must
  enforce access control. `X-Forwarded-For` is never trusted for the
  protection decision unless `apiscope.rate-limit.trusted-proxies` names
  the proxy.
- **Security headers** on APIScope UI/API responses only (host responses
  untouched): tight self-only CSP, `nosniff`, `X-Frame-Options: DENY`,
  `Referrer-Policy: no-referrer`, and `Cache-Control: no-store` on the API.
- **CORS is same-origin by default**; cross-origin needs an explicit
  `apiscope.cors.allowed-origins` allowlist.
- **Rate limiting** covers the whole APIScope API — chat + stream,
  reindex, mock-data, both execute endpoints, the models list and
  flow/trace reads — except the exempt polls: `status`, `endpoints`,
  `endpoint-metrics` and `graph/*`. `X-Forwarded-For` is trusted only
  from `apiscope.rate-limit.trusted-proxies`.
- **API keys live only in the AI service**: from its environment, or
  from LLM Settings at runtime (forwarded by Java in the protected
  request body, held in the AI service's memory only, cleared when it
  restarts). Keys are never stored/logged/echoed by Java, never
  persisted or logged by the AI service, and never returned — status and
  config responses report only key-configured booleans. Enter keys over
  HTTPS beyond your own machine.
- **The AI service is an internal API**: it binds loopback
  (`127.0.0.1:8765`) by default and the Java app is its only caller.
  If anything else can reach it, set the shared secret on both sides
  (`APISCOPE_AI_TOKEN` / `apiscope.ai-service.token`, sent as
  `X-APIScope-AI-Token`, constant-time compared) — without it, anyone
  who can reach the port can spend your LLM budget and read the index
  state. `GET /health` is the only unauthenticated route and returns
  just `{"status":"ok"}`. Provider calls go direct (no ambient proxy)
  and keys travel in headers, never URLs.
- **Status reports protection state** (`protection` in
  `GET /apiscope/api/status`: whether mutating endpoints are protected,
  whether an admin token is configured, and the two opt-out flags) —
  never the token itself. Setting `apiscope.admin-token` is recommended
  anywhere non-local callers need these actions.
- Input size limits and clean `400` errors on every APIScope endpoint;
  error responses never contain stack traces or internal paths.


---

## System Design

Techniques actually used, and why:

- **Graceful degradation everywhere** — the AI service is an optional
  sidecar. Down/misconfigured/disabled AI never blocks host boot or
  non-AI features; the UI shows a plain-English state
  (`starting`/`ready`/`unavailable`/`external`/`disabled`).
- **Embedded child process** — single-file zipapp extracted once to a
  content-hash-keyed cache (atomic rename + file lock), pinned
  dependencies pip-installed once into a cached venv, free loopback
  port, random per-launch token, argument-array launch (no shell),
  secret-redacted log forwarding, bounded restart with backoff +
  jitter, graceful stop on context close/JVM shutdown, and a Python
  parent-death watchdog for `kill -9` of the host.
- **Circuit breaker + bulkhead + bounded retries** (Java→AI) — fail
  fast while the service is down, half-open probe to recover, a
  semaphore bulkhead so AI calls cannot starve the host, retries with
  exponential backoff + jitter only for idempotent operations.
- **Timeouts on every call**, connection pooling/keep-alive on both
  hops (Java→Python, Python→providers via one shared httpx client),
  streaming end-to-end without buffering whole answers.
- **Caching where it pays** — model catalogue TTL cache (never across
  different entered keys), embedding cache with request coalescing,
  document fingerprint short-circuit so unchanged syncs are no-ops,
  short status-snapshot cache for UI polling.
- **Idempotent sync** — full-set document sync with fingerprint;
  either process can restart and the set re-syncs automatically.
- **sqlite-vec index** — one SQLite file, WAL mode, atomic
  transactions, embedding-identity marker (provider/model/dimension
  change re-embeds safely), corruption quarantine + resync, hybrid
  retrieval (sqlite-vec KNN cosine + BM25 + reciprocal-rank fusion +
  reranking).
- **Correlation IDs** — Java sends `X-Correlation-ID` on every AI call;
  Python logs it (never keys or bodies) and echoes it back.
- **Health vs readiness + metrics** — `/health` (liveness),
  readiness/index state, and request/latency/error/breaker counters in
  the status endpoint.
- **Bounded everything** — payload caps, provider concurrency
  semaphore, rate limits, capped caches/queues; all tunable by
  property/environment.

Deliberately not used: message queues, service mesh, distributed
locking, or a shared multi-writer index — the deployment shape is one
AI service per app/document set, so those would add weight without
buying reliability.

## Production

**Recommended shape:** run the AI service in **external mode** as its
own process/container per app, behind your normal process supervision,
with `APISCOPE_AI_TOKEN` set and the same value in
`apiscope.ai-service.token`. Embedded mode is for development and
single-host convenience; it works in production on one host, but
external mode separates lifecycle, logs, resources and upgrades.

- **Network:** keep the AI service on loopback or a private network.
  It speaks plain HTTP; if it must cross hosts, put it behind a
  TLS-terminating reverse proxy and keep the shared token set. Never
  expose `/internal/v1/*` publicly.
- **Host framework patches:** keep your Spring Boot line patched.
  APIScope does not use the `EndpointRequest`/`PathRequest` matchers
  affected by CVE-2026-59414, but your app might; use a fixed Boot
  release for your line.
- **Secrets:** provider keys live only in the AI service environment
  (or runtime LLM Settings, memory-only). Rotate the shared token by
  restarting both sides with the new value. Keys are never logged,
  persisted or returned.
- **Resources:** the AI service is a small Python process (tens of MB
  idle); size CPU for embedding bursts on reindex. Java adds no AI
  dependencies and no blocking boot cost.
- **Scaling limits (honest):** one AI service serves one document set
  (one aggregating app). SQLite is single-writer: do not share one
  index file between instances. For N app instances, run N AI
  services (embedded per instance also works — each gets its own
  child and index) or one external service per document set.
  Runtime LLM settings and usage counters are in-memory and reset on
  AI-service restart.
- **Backup/restore:** stop the AI service (or the embedded child by
  stopping the app) and copy the `.db` file
  (`APISCOPE_SQLITE_VEC_PATH`, or under the embedded cache
  `instances/<id>/apiscope-index.db`). Restore by copying it back.
  The index is also fully rebuildable: delete it and the Java app
  re-syncs and re-embeds automatically.
- **Upgrade/rollback:** upgrade the starter JAR; embedded mode
  re-extracts on content-hash change and reuses the dependency venv
  when pins are unchanged. Rollback is the previous JAR; the index
  file is forward/backward compatible within a major version, and
  deleting it always recovers by resync.
- **Observability:** `GET /apiscope/api/status` reports AI mode/state,
  index state/counts and call metrics; AI-service logs carry
  correlation IDs; child logs are forwarded with an `[APIScope AI]`
  prefix in embedded mode.

### Troubleshooting

| Symptom | Likely cause | Fix |
|---------|--------------|-----|
| UI: "AI service is starting automatically…" for a long time | First run is installing pinned Python dependencies | Wait; check host logs for pip progress. Offline? Pre-provision Python deps and set `embedded.install-dependencies=false`, or use external mode |
| UI: embedded unavailable, Python not found | No Python 3.11+ on PATH | Install Python 3.11+, or set `apiscope.ai-service.embedded.python-executable`, or switch to `mode=external` |
| Embedded child keeps restarting then gives up | Port conflict (fixed port), broken venv, or provider crash loop | Check `[APIScope AI]` log lines; unset fixed `embedded.port`; delete the cache dir to rebuild the venv |
| External mode unreachable | Service not running, wrong `base-url`, token mismatch | Start the service, check `base-url`, make `apiscope.ai-service.token` match `APISCOPE_AI_TOKEN` |
| Chat says index empty / not ready | Documents not synced or embedding provider down | Check status endpoint index state; verify embedding provider/model/key; use Reindex |
| Answers say "not found" for real endpoints | Retrieval threshold or stale index | Reindex; check `APISCOPE_RETRIEVAL_MIN_SCORE` |
| Orphan Python process after `kill -9` of Java | Host could not run shutdown hooks | The child's parent-death watchdog exits it within seconds; random port/token limit harm meanwhile |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for prerequisites, build/test/lint
commands, the module map, code rules and PR expectations.

## Known Limits

Stated honestly, so nothing here surprises you in production:

- **Python 3.11+ for AI features**: embedded mode auto-starts the
  bundled Python AI service; without Python (or with it disabled),
  Explorer / API Testing execute / Flow / tracing / graphs work and AI
  features report the reason in plain English. First embedded run
  needs network (or a pip cache) to install pinned dependencies once.
  Docker Compose is optional.
- **One AI service per document set**: the service holds one full-set
  index. Two Java apps syncing to the same AI service would overwrite
  each other's documents — give each aggregating app its own service
  (peers being aggregated do not need one).
- **Host AI beans are not used**: Spring AI `ChatModel` /
  `EmbeddingModel` / `VectorStore` beans in your app are ignored
  (support removed in the split); providers and the vector index live
  in the AI service. The index is a single SQLite + sqlite-vec file —
  sized for hundreds to thousands of endpoints, single-writer, not a
  general multi-instance vector database.
- **Runtime settings and usage are in-memory** in the AI service:
  restarting it reverts LLM Settings to its environment and clears
  usage counters. Keys are never persisted, by design.
- **No automatic model downloads**: Ollama models must be pulled by you;
  cloud model names are yours to keep current (Fetch models helps).
- **Chat answers only from the index**: while indexing runs or after it
  fails, a previous index keeps serving (banner says answers may be
  incomplete); with nothing indexed, chat answers
  `503 index-not-ready` instead of guessing. Mock data is LLM-only with
  no fallback — failures fill nothing.
- The sample app, tracing retention and graph caps keep their documented
  demo/developer-tool limits (see those sections).

## Known Issues & Fixes

Historical fixes from early development (kept for reference). The
pre-split Spring AI dependency problems that used to head this list are
gone entirely — Java carries no AI dependencies any more, so that whole
class of failure cannot recur.

| # | Issue | Fix |
|---|-------|-----|
| 4 | HTTP 405 on `/apiscope/api/chat` | Added `WebMvcConfigurer` with CORS + `@Qualifier` on `RequestMappingHandlerMapping` (chat is POST-only; there is no `GET /chat`) |
| 5 | HTTP 404 on `/apiscope` (no trailing slash) | `/` and `/apiscope` redirect to `/apiscope/`, which forwards to the bundled `index.html` (relative assets, context-path aware) |
| 6 | Endpoints not appearing in API Explorer | Fixed overly broad package filter (old package → specific internal packages only) |
| 7 | Ingestor ran before scanner (empty endpoint list) | Fixed `@Order`: scanner `@Order(1)`, ingestor `@Order(2)` |
| 8 | App crash on startup when the AI side failed | AI failures are isolated from startup — API Explorer always works even if AI chat cannot connect (today: a down/missing AI service degrades only AI features, with a plain-English banner) |

Sample-app limitations (deliberate demo scope, stated honestly):

- The legacy catalogue/order/payment area stores money as `double`
  (the billing area uses `BigDecimal` properly). Do not copy the legacy
  area's money handling into a real service.
- Stock adjustments echo the caller's `reason` but do not persist it
  (`reasonPersisted: false` — there is no stock-movement table), and the
  valuation report supports FIFO only because no cost layers are stored.
- Payments store no failure reason, so failure analysis reports counts
  only and says so instead of inventing a reason breakdown.

---

## What is it?

Standard API docs are just lists of endpoints. **APIScope** embeds a **RAG (Retrieval-Augmented Generation) Agent** directly into your browser, and adds a **Flow Tracer** tab that streams real-time Spring AOP execution events as you call your endpoints. Instead of searching through long tables, you can ask the documentation questions in plain English — and watch the full call chain light up live.

### The Core Idea
If a developer wants to know:
> *"How do I implement a partial refund using these APIs?"*

The agent reads your project's REST endpoints and generates the specific **React** or **Java** code snippets needed to make it work.

### Tech Stack

| Layer | Technology |
|-------|-----------|
| Backend | Java 21+ (build and host apps) + Spring Boot 3.5.16 (build/sample; host apps on Boot 3.x); Python 3.11+ AI service |
| AI / RAG | Python AI service (small ASGI app + uvicorn + httpx), hybrid vector + BM25 retrieval |
| LLM (cloud) | OpenAI `gpt-4o-mini`, Groq `llama-3.3-70b-versatile`, Google Gemini |
| LLM (local) | Ollama `llama3.2` + `nomic-embed-text` |
| Vector index | SQLite + sqlite-vec file in the AI service (WAL, identity marker, quarantined on corruption) |
| Tracing | W3C Trace Context, OpenTelemetry span conventions |
| Frontend | React 18 + Vite + Tailwind CSS |

### Why use this?
In large companies, developers waste hours trying to understand complex internal APIs. This project solves that by creating a "Pair Programmer" that lives inside your documentation.

---

*Built for the 2026 Open Source Community.* | **APIScope** by [@tharun423](https://github.com/tharun423) — repository: [opensect/apiscope](https://github.com/opensect/apiscope)

---

## Use Case: Streamlining Microservice Integration

### The Environment
Imagine a senior developer working on a "Payments & Ledger" microservice. The service has over **150+ endpoints**, complex DTO inheritance, and legacy documentation that hasn't been updated in months.

### The Problem (Traditional Workflow)
A new developer needs to implement a **Conditional Subscription Cancellation**.
1. **Search:** They open Swagger and search for "cancel." They find 5 different endpoints.
2. **Analysis:** They spend 45 minutes reading the schema for each to see which one handles "Refund Eligibility."
3. **Trial & Error:** They manually build a JSON payload, but the API returns a `400 Bad Request` because a hidden header was required.
4. **Outcome:** 3 hours wasted on research and debugging.

---

### The Solution (APIScope Workflow)
The developer opens `http://localhost:8080/apiscope` powered by the **APIScope** Spring Boot starter.

#### 1. Contextual Inquiry
The developer types into the embedded chat:
> *"How do I cancel a premium subscription but only trigger a partial refund if the user has been active for less than 15 days?"*

#### 2. Agentic Reasoning
The **APIScope** engine performs the following:
- **Vector Search:** Finds the `/subscriptions/{id}/terminate` and `/billing/refund/calculate` endpoints.
- **Context Injection:** Reads the endpoint summaries and request body schemas from the indexed documents.
- **Logic Synthesis:** Combines the two endpoints to produce a complete implementation.

#### 3. Instant Implementation
The agent responds with a step-by-step guide and code:
> "To handle this, you need to call the **Termination API** followed by the **Refund API**. Here is your implementation logic:"

```java
// Generated by APIScope Agent
public void handleSmartCancellation(String subId) {
    Subscription sub = subscriptionClient.getDetails(subId);

    // Logic based on your 15-day requirement
    boolean isEligible = sub.getDaysActive() < 15;

    TerminationRequest request = new TerminationRequest();
    request.setRefundType(isEligible ? "PARTIAL" : "NONE");

    apiClient.terminateSubscription(subId, request);
}
```
