# Contributing to APIScope

Thanks for helping improve APIScope. This guide covers local setup, the
module map, and the code rules every change is expected to follow.

## Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Java | 21+ to build this repo | Host apps using the starter need Java 17+ |
| Maven | 3.9+ | |
| Node.js | 20+ (CI uses 24) | Only for UI work |
| Ollama | Latest | Optional; only for live local-LLM testing |

## Build, test, lint

```bash
# Full backend build + tests (all modules)
mvn test

# Package everything, including the shaded starter JAR
mvn clean package

# Frontend (from apiscope-ui/)
npm ci
npm run lint    # must report 0 problems
npm run build   # bundles the UI into the starter's static resources
```

CI (`.github/workflows/ci.yml`) runs two jobs on every push/PR to `main`:
**Build & Test (Java 21)** (`mvn verify`) and **Lint Frontend**
(`npm ci`, `npm run lint`, `npm run build`). Both must be green.

## Run the sample app

```bash
mvn clean install -DskipTests
cd apiscope-sample-app
mvn spring-boot:run
```

Then open <http://localhost:8080/apiscope>. For local AI chat, install
Ollama, pull `llama3.2` + `nomic-embed-text`, and keep `ollama serve`
running (see the README for provider alternatives). For UI development,
run `npm run dev` in `apiscope-ui/` (Vite on port 5173, proxying to the
backend on 8080); run `npm run build` afterwards so the bundled UI in the
starter stays current.

## Module map

| Module | Responsibility |
|--------|----------------|
| `apiscope-core` | Endpoint scanning, ingestion/RAG retrieval, chat, status, API-testing mock data, rate limiting, security guards, peer aggregation |
| `apiscope-flow` | Flow Tracer (AOP call/SQL capture), API-testing execution, distributed tracing |
| `apiscope-spring-boot-starter` | Auto-configuration, per-provider LLM configs, bundled pre-built UI; this is what users depend on |
| `apiscope-sample-app` | Demo payments microservice used for manual testing |
| `apiscope-ui` | React frontend source (Vite + Tailwind) |

`apiscope-flow` deliberately does not depend on `apiscope-core`; keep it
that way. Shared behaviour is coordinated through properties and HTTP
contracts, not compile dependencies.

## Code rules

APIScope is a library inside someone else's application. That drives the
rules:

- **Never break the host app.** Missing keys, unreachable peers, tracing
  failures, unparseable DTOs — degrade gracefully, log a clear warning,
  and surface the state in the UI/status endpoint. No silent failures.
- **Modularity, small files.** One responsibility per file; aim under
  ~200 lines, split past ~300. Backend packages by responsibility
  (chat/config/ingestor/llm/retrieval/scanner/status/testing/tracing/…);
  frontend components render, hooks own state, `src/api` fetches,
  `src/constants` holds config.
- **SOLID.** Adding an LLM provider (or model catalogue, peer source, …)
  should mean adding one new file plus registration — not editing
  existing providers or core logic. Core depends on ports/abstractions;
  provider SDK specifics live only in provider files.
- **No hardcoded values.** URLs, model names, timeouts, limits and
  thresholds are `apiscope.*` properties with documented defaults
  (README Configuration Reference). Truly fixed strings (header names,
  path prefixes) are named constants in one obvious place.
- **Secrets stay secret.** API keys and tokens come from config/environment
  only; never log them, never return them from an endpoint, never store
  them in browser web storage.
- **Plain-English errors.** User-facing failures explain what happened and
  how to fix it, without stack traces, file paths, or raw exception
  messages.

## Tests

- Every behaviour change needs tests. Unique coverage only: no duplicate
  tests, no trivial getter tests, no assertions that only verify a mock
  was called. A test should fail if the behaviour breaks.
- Tests must not call real networks or LLMs — fake HTTP/LLM at the client
  seam. Keep them deterministic (no sleeps; inject clocks where needed).
- Do not weaken or delete existing assertions to make a change pass. If a
  new test exposes a real bug, fix the bug at the root cause.
- There is currently no frontend test setup; frontend changes are verified
  by lint + build. (Adding a lightweight vitest setup for pure
  utils/hooks is a welcome contribution.)

## Pull requests

- Keep PRs focused; describe what changed, why, and how it was verified
  (test counts, lint/build results).
- Update the README when behaviour, properties, or endpoints change —
  especially the Configuration Reference and Security sections.
- Note any behaviour change that forces a one-time re-embed/reindex or
  changes a default; these need explicit call-outs for users.
- CI must be green before merge.
