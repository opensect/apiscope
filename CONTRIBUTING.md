# Contributing to APIScope

Thanks for helping improve APIScope. This guide covers local setup, the
module map, and the code rules every change is expected to follow.

## Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Java | 21+ | To build this repo and for host apps (Java 21 bytecode, virtual threads) |
| Maven | 3.9+ | No Maven wrapper is bundled; install Maven yourself |
| Python | 3.11+ | For the AI service (`apiscope-ai-service/`) |
| Node.js | 20+ (CI uses 24) | Only for UI work |
| Ollama | Latest | Optional; only for live local-LLM testing |

## Build, test, lint

```bash
# Full backend build + tests (all modules)
mvn test

# Python AI service tests (from apiscope-ai-service/)
python3 -m venv .venv
.venv/bin/pip install -e ".[dev]"
.venv/bin/pytest

# Rebuild the embedded Python bundle after changing apiscope-ai-service/
python3 apiscope-ai-service/tools/build_embedded_zipapp.py
python3 apiscope-ai-service/tools/build_embedded_zipapp.py --check

# Package everything, including the shaded starter JAR
mvn clean package

# Frontend (from apiscope-ui/)
npm ci
npm run lint    # must report 0 problems (covers src + config files)
npm run build   # bundles the UI into the starter's static resources
cd .. && mvn install -DskipTests -pl apiscope-spring-boot-starter -am
                # puts the rebuilt bundle into your local Maven repo
```

CI (`.github/workflows/ci.yml`) runs three jobs on every push/PR to
`main` or `develop`: **Build & Test (Java 21)** (`mvn verify`), **Lint
Frontend** (`npm ci`, `npm run lint`, `npm run build`, plus a check that
the committed UI bundle in the starter is not stale), and **Test AI
Service (Python 3.12)** (`pip install -e ".[dev]"`, `pytest`, plus
checks that the embedded Python zipapp is not stale and that every
version string matches — see Releasing). The frontend job also fails
if the main JS bundle grows past ~650 KB uncompressed. CI runs with
read-only permissions, per-job timeouts, and cancels superseded runs
(except on `main`). All must be green. Dependabot
(`.github/dependabot.yml`) opens weekly grouped minor/patch update
PRs for npm, GitHub Actions, Maven and pip; major bumps come as
individual PRs.

## Run APIScope in a host app

Build and install the starter locally, add it to your own Spring Boot
3.x app on Java 21+ (see "Add APIScope to Your Own App" in the
README), then run that app:

```bash
mvn clean install -DskipTests
# In your host app (embedded mode is the default: the starter
# auto-starts the bundled Python AI service, Python 3.11+ required).
# For external mode, start apiscope-ai-service yourself and set
# apiscope.ai-service.mode=external in the host app.
APISCOPE_LLM_PROVIDER=ollama mvn spring-boot:run
```

The `APISCOPE_LLM_PROVIDER=ollama` prefix works because the embedded
AI service child receives an allowlisted slice of the Java process
environment: `APISCOPE_*` settings and the documented provider key
variables (`GEMINI_API_KEY`, `OPENAI_API_KEY`, `GROQ_API_KEY`,
`OLLAMA_BASE_URL`) pass through, unrelated host secrets do not, and
Java overrides the child's host/port/token/index path (dropping
`PYTHONPATH`/`PYTHONHOME`). So provider selection and keys set on the
host-app command reach the AI service. For external mode, set them
on the AI service process instead. Then open
<http://localhost:8080/apiscope/> (or your host app's port). For local
AI chat, install Ollama, pull `llama3.2` + `nomic-embed-text`, and
keep `ollama serve` running. Without Python 3.11+ the host app still
boots — only AI features report unavailable. For UI development,
run `npm run dev` in `apiscope-ui/` (Vite on port 5173, proxying to
the backend on 8080); run `npm run build` afterwards so the bundled
UI in the starter stays current.

## Module map

| Module | Responsibility |
|--------|----------------|
| `apiscope-core` | Endpoint scanning, status, rate limiting, security guards, peer aggregation, graph beans/database/traffic, thin AI-service client (document sync + proxying; no AI code or keys) |
| `apiscope-flow` | Flow Tracer (AOP call/SQL capture), API-testing execution, distributed tracing, graph topology |
| `apiscope-spring-boot-starter` | Auto-configuration and bundled pre-built UI; this is what users depend on (core + flow are shaded into it) |
| `apiscope-ai-service` | Python AI service: LLM providers (one file each), embeddings, vector index, hybrid retrieval, chat, model catalogues, runtime settings, usage, mock data. Internal HTTP API only; keys live here, never in Java |
| `apiscope-ui` | React frontend source (Vite + Tailwind) |

`apiscope-flow` deliberately does not depend on `apiscope-core`; keep it
that way. Shared behaviour is coordinated through properties and HTTP
contracts, not compile dependencies.

## Code rules

APIScope is a library inside someone else's application. That drives the
rules:

- **Never break the host app at runtime.** Missing keys, unreachable
  peers, tracing failures, unparseable DTOs — degrade gracefully, log a
  clear warning, and surface the state in the UI/status endpoint. No
  silent failures. (Invalid property *values* are the exception: they
  fail startup validation with a clear message.)
- **Modularity, small files.** One responsibility per file; aim under
  ~200 lines and split past ~300 as a guideline, not a hard rule — a few
  cohesive files (properties records, large controllers) legitimately
  run longer; do not split them mechanically. Backend packages by responsibility
  (aiservice/chat/config/scanner/status/testing/tracing/… in Java;
  providers/llm/index/retrieval/chat/mock/api in Python);
  frontend components render, hooks own state, `src/api` fetches,
  `src/constants` holds config.
- **SOLID.** Adding an LLM provider (or model catalogue, peer source, …)
  should mean adding one new file plus registration — not editing
  existing providers or core logic. Providers live only in the Python
  service (`apiscope_ai/providers/`, one file each, native REST — no
  provider SDKs); Java never gains AI dependencies.
- **No hardcoded values.** URLs, model names, timeouts, limits and
  thresholds are `apiscope.*` properties (Java) or environment variables
  (AI service) with documented defaults (README Configuration
  Reference). Truly fixed strings (header names, path prefixes) are
  named constants in one obvious place.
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

## Releasing

1. Bump the version everywhere — CI and the release workflow both
   fail if any of these disagree:
   - [ ] `mvn versions:set -DnewVersion=X.Y.Z` (parent + module POMs)
   - [ ] `pom.xml` SCM `<tag>vX.Y.Z</tag>`
   - [ ] `apiscope-ui/package.json` **and** both version fields in
     `apiscope-ui/package-lock.json` (top level and `packages[""]`;
     `npm install --package-lock-only` after editing `package.json`
     updates the lockfile)
   - [ ] `apiscope-ai-service/pyproject.toml`, then rebuild the
     embedded zipapp (`python3 apiscope-ai-service/tools/build_embedded_zipapp.py`)
   - [ ] `README.md` dependency snippet `<version>X.Y.Z</version>`
   - [ ] Rebuild the bundled UI if UI source changed (`npm run build`
     in `apiscope-ui/`) and commit the rebuilt bundle
   Then commit and tag `vX.Y.Z`. The release workflow's verify job
   (which has no access to any secret) re-runs the stale-UI,
   stale-zipapp and version-consistency checks, the tag-vs-POM
   check, the UI lint and the Python tests before the separate
   publish job signs or uploads anything.
2. Publish a GitHub release for that tag. The release workflow
   (`.github/workflows/release.yml`) fails if the tag does not match the
   POM version, then signs and deploys **only the parent POM and the
   starter** — `apiscope-core`/`apiscope-flow` are shaded into the
   starter JAR (those modules skip deploy/signing in their POMs).
3. `autoPublish` is off: the workflow only uploads a deployment bundle.
   A human must review and publish it in the Maven Central Portal
   (<https://central.sonatype.com/publishing>) before users can resolve
   the new version.
