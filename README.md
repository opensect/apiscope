
# APIScope

[![CI](https://github.com/opensect/apiscope/actions/workflows/ci.yml/badge.svg)](https://github.com/opensect/apiscope/actions/workflows/ci.yml)

**APIScope** is a Spring Boot starter that turns static API documentation (like Swagger) into an interactive AI agent. Add one dependency to your Spring Boot app and it scans your REST endpoints, indexes them for AI search (RAG), and serves a built-in web UI at `/apiscope/` — no annotations or extra config required. Provider, API-key and peer misconfiguration degrades gracefully (your app still starts and the UI explains what to fix); invalid property *values* (for example `apiscope.top-k=0`) fail startup validation with a clear message, like any Spring Boot configuration error.

**What you get:**

- **AI Chat** — ask questions about your APIs in plain English; answers cite the exact endpoints used, label assumptions, and say "not found" instead of inventing endpoints. Hybrid vector + keyword retrieval with reranking.
- **API Explorer** — every endpoint with inputs, outputs, constraints, deprecation and auth badges.
- **API Testing** — send real requests to your own app from the UI, with **LLM-generated mock data** filling the fields from what the API takes as input.
- **Flow Tracer** — watch the live method-call + SQL chain as an endpoint executes, and **distributed tracing** across microservices with OpenTelemetry-compatible trace context (service-to-service latency, failures, trace IDs).
- **Interactive Graph** — click through live service topology (animated traffic flow, error/latency heat), a function-call graph that lights up as a request executes, endpoint traffic charts, the Spring bean dependency graph, and the database schema linked to endpoints. Every node fetches live data from the backend.
- **Your choice of LLM** — Ollama (local, free), OpenAI, Groq or Google Gemini, one small provider file each; or keep your own Spring AI beans.
- **Failures are visible** — in-chat banners and per-view error states show backend/index/provider health in plain English where it matters. No silent failures.
- **Configure the LLM from the UI** — the LLM Settings dialog (gear icon) sets the chat and embedding provider, model and API key at runtime, fetches the models your key can use so you can pick one, and shows LLM usage (requests and provider-reported tokens). Keys are held in memory only and never returned.
- **Works for monoliths and microservices** — all common controller styles, parameter types and DTO shapes; hundreds of endpoints are fine.
- **Multi-service index** — optionally aggregate peer services' endpoints into one chat/Explorer (embedded locally, service-labelled, stale-safe when a peer is down).
- **Protected by default** — reindex, mock generation and execute endpoints require loopback, an admin token, or a logged-in user; read-only views keep working (see [Security](#security) for exactly which reads are open).

---

## Table of Contents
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
- [Contributing](#contributing)
- [Known Issues & Fixes](#known-issues--fixes)
- [What Is It?](#what-is-it)
- [Use Case: Streamlining Microservice Integration](#use-case-streamlining-microservice-integration)

---

## Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Java | 21+ (to build this repo and for host apps — the starter is Java 21 bytecode and uses virtual threads) | [Download](https://adoptium.net/) |
| Maven | 3.9+ (no Maven wrapper is bundled; install Maven yourself) | [Download](https://maven.apache.org/download.cgi) |
| Node.js | 20+ (CI uses 24) | Only needed for UI development |
| Ollama | Latest | Only needed for the local LLM — [Download](https://ollama.com/download) |



---

## Project Structure

```
APIScope/
├── apiscope-core/                 # Core RAG scanning, chat logic & status endpoint
├── apiscope-flow/                 # Flow Tracer (execution tracing)
├── apiscope-spring-boot-starter/  # Auto-configuration, LLM providers & bundled UI
├── apiscope-sample-app/           # Runnable demo application
└── apiscope-ui/                   # React frontend source (Vite)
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

### 3. Run with Ollama (Local, Free)

> Runs entirely on your machine — no API key, no cost, no SSL issues.

**Step 1:** Install Ollama from [https://ollama.com/download](https://ollama.com/download)

**Step 2:** Pull the required models (one-time setup):
```bash
ollama pull llama3.2
ollama pull nomic-embed-text
```

**Step 3:** Start Ollama:
```bash
ollama serve
```

**Step 4:** Run the sample app:
```bash
cd apiscope-sample-app
mvn spring-boot:run
```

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

Pick an LLM provider (see [LLM Providers](#llm-providers)) — for example,
local and free with Ollama:

```properties
apiscope.llm.provider=ollama
```

plus the provider's client library (`spring-ai-starter-model-ollama` for
Ollama, `spring-ai-openai` for OpenAI/Groq/Gemini — they are optional
dependencies of the starter so you only carry the SDK you use). Start your
app and open `http://localhost:8080/apiscope/` (`/` and `/apiscope`
redirect there, context-path aware). Your
endpoints are scanned and indexed automatically; provider/key/peer
misconfiguration (missing API key, embedding model down, peer unreachable)
never stops your app starting — the UI and status endpoint explain what to
fix. Invalid property values are different: they fail startup validation
with a clear message, so a typo'd limit cannot silently do the wrong thing.

Optional switches: `apiscope.flow.enabled=true` for the Flow Tracer,
`apiscope.tracing.enabled=true` for distributed tracing,
`apiscope.peers=billing=http://billing:8080,user=http://user:8080` to
aggregate peer services into one index (see
[Multi-Service Aggregation](#multi-service-aggregation)), and
`apiscope.admin-token` to allow protected actions from non-local callers.
See the [Configuration Reference](#configuration-reference).

---

## Running the Sample App

Once started, the backend runs on **http://localhost:8080**.

You can also pass the profile at runtime:

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=ollama
```

The sample app's **code** is independent of APIScope: no APIScope
annotations, imports or API calls anywhere in the sample source. The build
and configuration carry deliberate demo wiring — the starter dependency and
the Ollama client library in `apiscope-sample-app/pom.xml`, the APIScope
parent POM, `apiscope.*` settings in `application.properties`, and an
`ollama` profile. Delete the starter dependency and those settings and it
is still a fully working Spring Boot app. That is the point: it shows what
a real host application looks like, with APIScope observing it from the
outside.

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
# Terminal 1: downstream billing instance
cd apiscope-sample-app
mvn spring-boot:run -Dspring-boot.run.arguments="\
  --server.port=8081 --spring.application.name=billing-service \
  --apiscope.tracing.enabled=true --apiscope.peer-token=demo-peer-token \
  --apiscope.vector-store-path=/tmp/billing-vector-store.json"

# Terminal 2: payment instance, downstream + peer pointing at billing
mvn spring-boot:run -Dspring-boot.run.arguments="\
  --server.port=8080 --spring.application.name=payment-service \
  --sample.downstream.base-url=http://localhost:8081 \
  --apiscope.tracing.enabled=true \
  --apiscope.peers=billing-service=http://localhost:8081 \
  --apiscope.peer-token=demo-peer-token \
  --apiscope.vector-store-path=/tmp/payment-vector-store.json"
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
mvn spring-boot:run -Dspring-boot.run.arguments="--spring.profiles.active=ollama,security-demo"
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
| `GET` | `/apiscope/api/status` | Backend/index/LLM-provider health — index state (`ready`/`indexing`/`failed`/`empty`/`unavailable`), last error, chat & embedding provider/model/key-configured flags, per-peer aggregation state (labels/counts only, never URLs/token), and protection state |
| `POST` | `/apiscope/api/chat` | RAG chat — body: `{"question": "...", "history": [{"role": "user", "content": "..."}]}` (history optional), response: `{"answer": "...", "sources": [{"method": "GET", "path": "/api/users", "serviceName": "user-service"}]}`. An LLM failure answers `502 {error, kind: "llm-error"}` |
| `POST` | `/apiscope/api/chat/stream` | Streaming RAG chat (SSE: `sources` JSON array first, then `token`, `done`, and `error` events whose data is JSON `{error, kind}`) |
| `POST` | `/apiscope/api/admin/reindex` | Refresh peers + force a full re-embedding of all endpoints (rate-limited; protected — loopback, valid `X-ApiScope-Admin-Token`, or logged-in user; see [Security](#security)) |
| `POST` | `/apiscope/api/testing/execute` | API Testing: run one real request against your own app (protected; see [Security](#security)) |
| `POST` | `/apiscope/api/testing/mock-data` | API Testing: generate mock input values for an endpoint (protected; LLM only, no fallback; never sends anything; optional `serviceName` selects a peer endpoint) |
| `GET` | `/apiscope/api/llm/models?provider=gemini` | List models your API key can use, with capability/token-limit details (see LLM Providers). Readable remotely and rate-limited, because each call spends a request against your key |
| `POST` | `/apiscope/api/llm/models` | Same list, but with an API key entered in LLM Settings (body `{provider, apiKey}`; the key is used for that one call, never stored/logged/echoed; protected like reindex) |
| `GET` | `/apiscope/api/llm/config` | Current effective chat/embedding provider, model, source (runtime/properties/host) and key-set flags for LLM Settings — never the keys |
| `POST` | `/apiscope/api/llm/config/chat` | Set runtime chat provider/model/key from the UI (protected; in memory only; overrides properties until cleared or restart) |
| `POST` | `/apiscope/api/llm/config/embedding` | Set runtime embedding provider/model/key (protected; triggers a background reindex because the embedding identity changed) |
| `POST` | `/apiscope/api/llm/config/chat/clear` | Drop the runtime chat override, back to properties/host beans (protected) |
| `POST` | `/apiscope/api/llm/config/embedding/clear` | Drop the runtime embedding override and reindex with the property/host model (protected) |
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
configured LLM (Ollama/OpenAI/Groq/Gemini or your host model) reads the
endpoint's params and request-body fields and invents realistic,
context-aware fake values (consistent names/emails, amounts, dates and IDs;
nested bodies generated in full). The reply is strictly validated (only
known fields, type-checked, complete, secret-looking fields always become
placeholders like `test-password-123`). Success answers
`{source: "llm", provider, message, values}`.

The LLM is the **only** generator — there is no fallback. Failures fill
nothing and answer `{error, kind}` in plain English: `503`
`llm-not-configured` when no LLM is configured or its API key is missing
(the message names what is missing and how to configure it), `502`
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

- **Hardening pass** — Java 21+ host requirement stated honestly,
  context-path-aware UI redirects, peer-token protection on the endpoints
  payload, loopback-only trace/graph reads, chat LLM failures as
  `502 {error, kind}`, `apiscope.llm.timeout-seconds`, automatic re-ingest
  when the embedding provider/model changes, and a sample app whose H2
  console is off by default and whose demo clients propagate downstream
  status/Location honestly.

- **Interactive Graph view** — service topology with animated live traffic,
  function-call flow graph, endpoint traffic charts/heatmap, bean
  dependency graph and database schema view; see
  [Interactive Graph](#interactive-graph).
- **Multi-service aggregated index** — `apiscope.peers` aggregates peer
  services' endpoints into one chat/Explorer, embedded locally with
  service-labelled sources; see
  [Multi-Service Aggregation](#multi-service-aggregation).
- **Response schema extraction** — `responseFields` mirror request-body
  fields in the Explorer, endpoints API and chat context.
- **Protected by default** — mutating/costly endpoints require loopback,
  an admin token, or a logged-in user (see [Security](#security)).
- **Repo polish** — [CONTRIBUTING.md](CONTRIBUTING.md) with build/test
  commands, module map and code rules.

- **Multi-provider LLM** — Ollama, OpenAI, Groq and Google Gemini, one small
  provider file each, selected with `apiscope.llm.provider`; separate
  embedding provider (Groq chat pairs with Ollama embeddings by default).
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

APIScope can build its own chat and embedding models for a selected provider,
or (default) use whatever `ChatClient.Builder` / `EmbeddingModel` beans your
app already provides.

Set `apiscope.llm.provider` to select a provider explicitly:

| Provider | `apiscope.llm.provider` | API key env var | Default chat model | Default embedding model | Notes |
|----------|------------------------|-----------------|--------------------|------------------------|-------|
| Ollama (local) | `ollama` | — (no key) | `llama3.2` | `nomic-embed-text` | Free, offline; requires `ollama serve` + pulled models. Add `spring-ai-starter-model-ollama` to your app. |
| OpenAI | `openai` | `OPENAI_API_KEY` | `gpt-4o-mini` | `text-embedding-3-small` | Add `spring-ai-openai` to your app. |
| Groq | `groq` | `GROQ_API_KEY` | `llama-3.3-70b-versatile` | — | **Groq has no embeddings API** — chat pairs with Ollama embeddings by default (see below). Add `spring-ai-openai` to your app. |
| Google Gemini | `gemini` | `GEMINI_API_KEY` | `gemini-4-hydrogen` | `gemini-embedding-001` | AI Studio key via Google's OpenAI-compatible endpoint. Add `spring-ai-openai` to your app. |
| Host-provided (default) | *(unset)* | — | your app's model | your app's model | Original behaviour: APIScope uses your Spring AI beans as-is. |

> **Why the extra dependency?** The provider client libraries
> (`spring-ai-openai`, `spring-ai-starter-model-ollama`) are *optional* dependencies of the
> starter, so Ollama-only or host-model users are not forced to carry cloud
> SDKs. The trade-off is one extra dependency line when you select a cloud
> provider. If the library is missing, APIScope logs a warning naming the
> dependency and reports that side as not configured — your app still starts
> and the API Explorer still works.

### Examples

Groq chat + Ollama embeddings (default pairing, since Groq has no embeddings):

```properties
apiscope.llm.provider=groq
# export GROQ_API_KEY=...   (or apiscope.llm.api-key=...)
# embedding-provider defaults to ollama for groq; keep ollama serve running
```

Gemini for both chat and embeddings:

```properties
apiscope.llm.provider=gemini
# export GEMINI_API_KEY=...
```

Mix and match — embedding provider is independent of chat provider:

```properties
apiscope.llm.provider=groq
apiscope.llm.embedding-provider=gemini
# export GROQ_API_KEY=... and GEMINI_API_KEY=...
```

### Behaviour notes

- **Missing/invalid key or provider** never crashes your app: that side is
  simply not configured, a warning names the env var to set, and
  `GET /apiscope/api/status` shows `configured: false` with the selected
  provider/model and `apiKeyRequired`/`apiKeyConfigured` flags. Keys are
  never logged or returned by any endpoint.
- When a provider is explicitly selected, APIScope does **not** silently
  fall back to host models, and its models are not registered as
  `ChatModel`/`EmbeddingModel` beans, so your own Spring AI wiring is never
  hijacked or made ambiguous. A host-defined `LlmPort` or `VectorStore`
  bean still wins.
- Changing the embedding provider/model changes the vector space: the
  persisted store's marker records the embedding provider/model, and a
  mismatch (or an old marker without that record) triggers one automatic
  re-ingest at startup. You can also force it any time with
  `POST /apiscope/api/admin/reindex`.
- Chat/embedding HTTP calls APIScope makes itself carry explicit timeouts:
  `apiscope.llm.timeout-seconds` (default 180, clamped to 1–600) is the
  read timeout; a hung provider surfaces as a `502 llm-error` chat answer
  instead of blocking forever. Host-provided models keep your own
  client timeouts.

### Which models can my API key use?

Model names change as providers evolve, so APIScope can ask the provider
directly. In the UI, **View available models** (AI Chat header) lists every
model your configured key can use — display name, exact model id with a
copy button, chat/embedding capability, token limits where the provider
reports them, and a marker on the model you are currently configured with.
Copy an id into `apiscope.llm.chat-model` or
`apiscope.llm.embedding-model` — or skip properties entirely and use LLM
Settings below.

The same data is available as an API:

```
GET /apiscope/api/llm/models?provider=gemini
```

`provider` is `ollama`, `openai`, `groq` or `gemini` and defaults to the
configured chat provider. The provider does not have to be selected — with
only `GEMINI_API_KEY` set, `?provider=gemini` already works, which makes it
easy to sanity-check model names before switching. Gemini is queried via
Google's native `GET /v1beta/models` API (key in the `x-goog-api-key`
header, all pages merged) for the richest details; OpenAI/Groq use their
OpenAI-compatible `GET /models`, Ollama uses `GET /api/tags`. The response
is `{provider, configuredChatModel, configuredEmbeddingModel, models[]}`
with each model carrying `id`, `displayName`, `description`,
`inputTokenLimit`, `outputTokenLimit`, `supportedMethods`, `chat`,
`embedding`, `configuredChat`, `configuredEmbedding`, sorted chat-capable
first. The endpoint is rate-limited (each call spends a request against
your key); the key itself is never returned. Failures answer
`{error, kind}` in plain English: `503 llm-not-configured` (no
provider/key — the message names the env var to set), `502
llm-key-rejected`, `502 llm-unreachable`, `502 llm-error`.

### Configure from the frontend (LLM Settings)

The gear icon in the sidebar (or the top bar on small screens) opens
**LLM Settings**: separate **Chat** and **Embeddings** sections, each with
a provider dropdown, a model field, a masked API-key field, **Fetch
models**, **Save** and **Clear**. This is the quickest way to try Gemini:
pick Gemini, paste your key, fetch the models your key can use, click one
to fill the model field, and Save — no restart, no properties edit.

- **Runtime only, in memory**: settings apply immediately and override
  `apiscope.llm.*` properties. They are never written to disk, never
  logged, and never returned to the frontend (only "key set / not set").
  Restarting the app clears them; **Clear** reverts that side to the
  properties/host configuration at once.
- **Chat and embeddings are independent**: changing chat never touches
  embeddings. Changing embeddings rebuilds the embedding client and
  triggers a background reindex (the vector identity changed); the chat
  view shows the index state while it runs. This needs APIScope's own
  vector store — with a host-provided `VectorStore` bean the embedding
  side stays host-owned and the dialog says so.
- **Fetch models** uses the key currently typed in the form (even before
  saving) or the already-configured key. The entered key is sent once to
  the protected backend endpoint — never in a URL, never stored.
- **Usage**: the dialog shows in-memory usage per provider + model +
  capability (chat/embedding) — requests, errors, last used, and prompt/
  completion/total tokens **only where the provider reports them**
  (otherwise "unavailable"; numbers are never estimated). Covers chat
  (including streaming), mock-data generation and embedding calls. Reset
  is protected; counters clear on restart.
- **Protection**: saving/clearing config, fetching models with an entered
  key, and resetting usage require loopback, the admin token, or a
  logged-in user — the same policy as reindex. The dialog prompts for the
  admin token on `403`. Use HTTPS before entering a key from anywhere
  beyond your own machine. Disable the whole feature with
  `apiscope.llm.runtime-config-enabled=false`.

---

## Configuration Reference

| Property | Default | Description |
|----------|---------|-------------|
| `apiscope.enabled` | `true` | Enable/disable APIScope entirely — chat, Explorer, API Testing, Flow Tracer, tracing and Graph all turn off |
| `apiscope.system-prompt` | built-in prompt | Custom chat system prompt. Must contain the `{context}` placeholder where retrieved API documentation goes; a prompt without it is ignored (with a startup warning) and the built-in prompt is used instead |
| `apiscope.top-k` | `5` | Documents retrieved per chat question (1–50) |
| `apiscope.vector-store-path` | `./apiscope-vector-store.json` | Persisted vector store file (plus `.meta` sidecar) |
| `apiscope.admin-token` | *(unset)* | Shared secret for protected endpoints: non-loopback callers may send a matching `X-ApiScope-Admin-Token` header (constant-time compared; never logged/returned) |
| `apiscope.peers` | *(empty)* | Shared peer list for aggregation **and** tracing: optionally labelled base URLs (`billing=http://billing:8080`), comma-separated. Wins over `apiscope.tracing.peers` when set |
| `apiscope.peer-token` | *(unset)* | Shared peer token sent as `X-ApiScope-Peer-Token` for aggregation + span collection. Wins over `apiscope.tracing.peer-token` when set |
| `apiscope.index.peer-refresh-seconds` | `300` | How often peer endpoints are re-fetched for the aggregated index; `0` disables periodic refresh (startup + reindex still refresh) |
| `apiscope.index.peer-timeout-seconds` | `5` | Per-peer endpoint fetch timeout |
| `apiscope.index.peer-max-response-kb` | `1024` | Per-peer endpoint payload size cap |
| `apiscope.security.allow-remote-admin` | `false` | Explicit opt-out: allow non-loopback reindex + mock-data generation without token/login. Does **not** unprotect execute endpoints |
| `apiscope.rate-limit.enabled` | `true` | Per-IP rate limiting across the APIScope API (chat + stream, reindex, mock-data, execute, models list, flow/trace reads). Exempt: `status`, `endpoints`, `endpoint-metrics` and `graph/*` polls |
| `apiscope.rate-limit.requests-per-minute` | `20` | Rate limit budget per IP |
| `apiscope.rate-limit.trusted-proxies` | *(empty)* | Exact proxy IPs whose `X-Forwarded-For` may be trusted; empty = never trust it |
| `apiscope.cors.allowed-origins` | *(empty = same-origin only)* | Explicit CORS allowlist for `/apiscope/api/**`; set e.g. `http://localhost:5173` only when running the UI dev server separately. Never a wildcard, never with credentials |
| `apiscope.llm.provider` | *(unset = host beans)* | Chat provider: `ollama`, `openai`, `groq` or `gemini` |
| `apiscope.llm.embedding-provider` | chat provider (Groq → `ollama`) | Embedding provider: `ollama`, `openai` or `gemini` (Groq has no embeddings) |
| `apiscope.llm.api-key` | env var per provider | Chat API key (`GROQ_API_KEY` / `GEMINI_API_KEY` / `OPENAI_API_KEY`) |
| `apiscope.llm.embedding-api-key` | embedding env var, then `api-key` if same provider | Embedding API key |
| `apiscope.llm.chat-model` | per provider (see table) | Chat model override |
| `apiscope.llm.embedding-model` | per provider (see table) | Embedding model override |
| `apiscope.llm.base-url` | per provider | Chat endpoint base URL override |
| `apiscope.llm.embedding-base-url` | `base-url` if same provider, else per provider | Embedding endpoint base URL override |
| `apiscope.llm.timeout-seconds` | `180` | Read timeout for chat/embedding calls APIScope makes itself (clamped to 1–600) |
| `apiscope.llm.models-timeout-seconds` | `10` | Timeout for the list-models call (`GET /apiscope/api/llm/models`) |
| `apiscope.llm.models-page-size` | `100` | Page size for providers that page their model list (Gemini; max 1000) |
| `apiscope.llm.runtime-config-enabled` | `true` | Allow configuring chat/embedding provider, model and API key at runtime from the LLM Settings dialog (in memory only; protected endpoints) |
| `apiscope.llm.usage-max-entries` | `100` | Cap on tracked provider/model/capability usage combinations (overflow folds into an `other` row) |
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
| `apiscope.graph.max-beans` | `300` | Bean-graph node cap |
| `apiscope.graph.recent-traces-limit` | `20` | Traces returned per node/edge click |
| `apiscope.graph.record-all-requests` | `true` | With tracing on, record server spans for ordinary traffic too (sampling applies) so Topology has data; `false` restores header-only tracing |
| `apiscope.retrieval.candidate-pool-size` | `20` | Hybrid-search candidates gathered before reranking |
| `apiscope.retrieval.min-score` | `0.15` | Minimum reranked score (0–1); below it chat answers "not found in the scanned APIs" |
| `apiscope.testing.connect-timeout-seconds` | `5` | API Testing execute connect timeout |
| `apiscope.testing.read-timeout-seconds` | `30` | API Testing execute read timeout |
| `apiscope.testing.max-request-body-chars` | `100000` | API Testing execute request-body cap |
| `apiscope.testing.max-response-kb` | `256` | API Testing execute response-body cap |
| `apiscope.flow.connect-timeout-seconds` | `5` | Flow Tracer connect timeout |
| `apiscope.flow.read-timeout-seconds` | `45` | Flow Tracer read timeout |
| `spring.ai.ollama.base-url` | `http://localhost:11434` | Ollama server URL (host-provided Ollama only; ignored when `apiscope.llm.provider` is set) |
| `spring.ai.ollama.chat.options.model` | `llama3.2` | Ollama chat model (host-provided Ollama only) |
| `spring.ai.ollama.embedding.options.model` | `nomic-embed-text` | Ollama embedding model (host-provided Ollama only) |

## Compatibility

- **Spring Boot 3.x on Java 21+** (jakarta namespace) with Spring MVC.
  The starter is compiled to Java 21 bytecode and the Flow Tracer runs
  executions on virtual threads, so a Java 17 host cannot load it
  (servlet) is the supported target. The sample app and starter are built
  and tested against Boot 3.4 / Spring AI 1.0.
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
- **Fetch + local embedding**: each peer's `GET /apiscope/api/endpoints`
  payload is fetched (http/https only, redirects not followed, timeout
  and size cap from `apiscope.index.*`, peer-token header when configured;
  with a peer token set, that endpoint answers `403` to remote callers
  without the peer/admin token or a login)
  and embedded **locally** with the local embedding model — peer vectors
  are never imported, so everything lives in one consistent vector space.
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

Chat uses **hybrid retrieval**: BM25 keyword scoring over endpoint metadata
(path segments, method, controller/package, parameter and body-field names,
description) plus vector similarity, fused with reciprocal rank fusion
(ranks are comparable even though BM25 and embedding scores are not), then
reranked with metadata signals from your question (method/path/controller
mentions, exact parameter names). Exact path/parameter hits outrank vague
semantic matches. The best `apiscope.top-k` endpoints become the LLM
context and are returned as `sources` (and as the first SSE `sources`
event when streaming). Below `apiscope.retrieval.min-score`, chat answers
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
- **Read exposure, explicitly**: `status`, `endpoint-metrics`, the models
  list and the Graph **beans / database / traffic** reads are readable by
  remote callers and exempt from rate limiting (the UI polls them; they
  are served from cached graphs and in-memory buckets). That means a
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
- **API keys** come from config/environment, or from LLM Settings at
  runtime (in memory only, protected endpoints, cleared on restart), and
  are never logged or returned — status and config responses report only
  key-configured booleans. Enter keys over HTTPS beyond your own machine.
- **Status reports protection state** (`protection` in
  `GET /apiscope/api/status`: whether mutating endpoints are protected,
  whether an admin token is configured, and the two opt-out flags) —
  never the token itself. Setting `apiscope.admin-token` is recommended
  anywhere non-local callers need these actions.
- Input size limits and clean `400` errors on every APIScope endpoint;
  error responses never contain stack traces or internal paths.


---

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for prerequisites, build/test/lint
commands, the module map, code rules and PR expectations.

## Known Issues & Fixes

Historical fixes from early development (kept for reference):

| # | Issue | Fix |
|---|-------|-----|
| 2 | `NoSuchMethodError` on `setObservationConvention` | Removed hardcoded `spring-ai-core:1.0.0-M6` — all versions now governed by `spring-ai-bom:1.0.0` |
| 3 | `spring-ai-core:1.0.0` not found on Maven Central | Replaced with `spring-ai-model` + `spring-ai-vector-store` + `spring-ai-client-chat` (GA split artifacts) |
| 4 | HTTP 405 on `/apiscope/api/chat` | Added `WebMvcConfigurer` with CORS + `@Qualifier` on `RequestMappingHandlerMapping` (chat is POST-only; there is no `GET /chat`) |
| 5 | HTTP 404 on `/apiscope` (no trailing slash) | `/` and `/apiscope` redirect to `/apiscope/`, which forwards to the bundled `index.html` (relative assets, context-path aware) |
| 6 | Endpoints not appearing in API Explorer | Fixed overly broad package filter (old package → specific internal packages only) |
| 7 | Ingestor ran before scanner (empty endpoint list) | Fixed `@Order`: scanner `@Order(1)`, ingestor `@Order(2)` |
| 8 | App crash on startup due to SSL/TLS error | Wrapped `vectorStore.add()` in try-catch — API Explorer always works even if AI chat cannot connect |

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
| Backend | Java 21+ (build and host apps) + Spring Boot 3.4.0 |
| AI / RAG | Spring AI 1.0.0 GA, hybrid vector + BM25 retrieval |
| LLM (cloud) | OpenAI `gpt-4o-mini`, Groq `llama-3.3-70b-versatile`, Google Gemini |
| LLM (local) | Ollama `llama3.2` + `nomic-embed-text` |
| Vector Store | Spring AI `SimpleVectorStore` (in-memory, persisted to disk with validity marker) |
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
