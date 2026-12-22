"""Production-readiness hardening regressions (audit fix list)."""

from __future__ import annotations

import asyncio
import gzip
import importlib.util
import inspect
import json
import logging
import os
import sqlite3
import stat
import threading
from pathlib import Path

import httpx
import pytest

from apiscope_ai.api.asgi import AsgiApp, Response, Router
from apiscope_ai.chat.service import _context
from apiscope_ai.errors import ApiError
from apiscope_ai.index.documents import Document, IndexedDocument
from apiscope_ai.index.service import IndexService
from apiscope_ai.index.store import SqliteVecStore, StoreError, _is_corruption
from apiscope_ai.llm import catalog_parsers
from apiscope_ai.llm.embedding_cache import EmbeddingCache
from apiscope_ai.llm.runtime_config import LlmConfigError, RuntimeLlmConfig
from apiscope_ai.llm.sides import resolve_sides
from apiscope_ai.llm.usage import UsageRecorder
from apiscope_ai.mock.endpoint import parse_endpoint
from apiscope_ai.observability import Metrics
from apiscope_ai.providers.base import ProviderError, Side, base_url_problem
from apiscope_ai.providers.groq import GroqClient
from apiscope_ai.providers.ollama import OllamaClient
from apiscope_ai.providers.openai_compatible import OpenAiCompatibleClient
from apiscope_ai.retrieval.keyword import KeywordScorer
from apiscope_ai.retrieval.service import RetrievedEndpoint
from apiscope_ai.services import _startup_validation_warnings
from apiscope_ai.settings import Settings
from apiscope_ai.transport import SharedHttpClient, TransportError

from conftest import make_document, sync_documents


# 1. httpx decompression: identity only, gzip bomb rejected pre-read

def test_gzip_bomb_rejected_and_identity_requested():
    seen = {}

    def handler(request):
        seen["accept-encoding"] = request.headers.get("accept-encoding")
        bomb = gzip.compress(b"x" * 5_000_000)
        assert len(bomb) < 100_000  # tiny on the wire, huge expanded
        return httpx.Response(
            200, content=bomb,
            headers={"Content-Encoding": "gzip",
                     "Content-Type": "application/json"})

    async def run():
        http = SharedHttpClient(
            transport=httpx.MockTransport(handler),
            max_response_bytes=1024 * 1024)
        with pytest.raises(TransportError) as caught:
            await http.post("https://provider.test/v1/chat",
                            json={}, headers={}, timeout_seconds=5,
                            label="test")
        assert caught.value.kind == "bad_encoding"
        async with http.stream(
                "POST", "https://provider.test/v1/chat", json={},
                headers={"Accept-Encoding": "gzip"},
                timeout_seconds=5, label="test") as resp:
            await resp.aread()  # never reached: rejected on entry
        await http.aclose()

    with pytest.raises(TransportError) as caught:
        asyncio.run(run())
    assert caught.value.kind == "bad_encoding"
    # Even a caller asking for gzip is forced to identity.
    assert seen["accept-encoding"] == "identity"


# 2. Overall deadlines, wait_loaded, uvicorn pins

class _SlowTransport(httpx.AsyncBaseTransport):
    async def handle_async_request(self, request):
        await asyncio.sleep(0.4)
        return httpx.Response(200, json={"ok": True}, request=request)


def test_provider_deadline_timeout_and_busy():
    async def run():
        http = SharedHttpClient(transport=_SlowTransport(),
                                max_concurrency=1)
        with pytest.raises(TransportError) as caught:
            await http.post("https://p.test/x", json={}, headers={},
                            timeout_seconds=0.05, label="t")
        assert caught.value.kind == "timeout"
        first = asyncio.ensure_future(http.post(
            "https://p.test/x", json={}, headers={},
            timeout_seconds=5, label="t"))
        await asyncio.sleep(0.05)  # first holds the semaphore
        assert http.waiting == 0
        with pytest.raises(TransportError) as caught:
            await http.post("https://p.test/x", json={}, headers={},
                            timeout_seconds=0.05, label="t")
        assert caught.value.kind == "busy"
        await first
        await http.aclose()

    asyncio.run(run())


def test_wait_loaded_timeout_is_503_index_not_ready():
    class Runtime:
        def embedding_snapshot(self):
            return Side("ollama", "m", "http://localhost:11434"), None

    class Store:
        def load(self, identity):
            raise AssertionError

        def sync(self, *args):
            pass

        def query(self, vector, limit):
            return None

        def close(self):
            pass

    index = IndexService(Runtime(), Store(), load_timeout_seconds=0.05)
    with pytest.raises(ApiError) as caught:
        asyncio.run(index.wait_loaded())
    assert caught.value.status == 503
    assert caught.value.kind == "index-not-ready"
    assert caught.value.retry_after_seconds == 5


def test_uvicorn_pins_and_limit_concurrency(tmp_path, monkeypatch):
    import apiscope_ai.__main__ as main_module

    captured = {}
    monkeypatch.setenv("APISCOPE_SQLITE_VEC_PATH",
                       str(tmp_path / "store.db"))
    monkeypatch.setenv("APISCOPE_AI_MAX_CONCURRENCY", "17")
    monkeypatch.setattr(main_module.uvicorn, "run",
                        lambda app, **kwargs: captured.update(kwargs))
    main_module.main()
    assert captured["http"] == "h11"
    assert captured["loop"] == "asyncio"
    assert captured["lifespan"] == "on"
    assert captured["limit_concurrency"] == 17


# 3. Store: corruption-only quarantine, chmod, byte-cap retention

def test_store_non_corruption_errors_keep_file(tmp_path, monkeypatch):
    path = tmp_path / "vec.db"
    path.write_bytes(b"healthy-ish")
    store = SqliteVecStore(str(path))

    def locked(identity):
        raise sqlite3.OperationalError("database is locked")

    monkeypatch.setattr(store, "_load", locked)
    with pytest.raises(StoreError):
        store.load("ollama|m|base")
    assert path.read_bytes() == b"healthy-ish"
    assert not list(tmp_path.glob("vec.db.quarantined-*"))
    assert _is_corruption(sqlite3.DatabaseError(
        "file is not a database"))
    assert _is_corruption(sqlite3.DatabaseError(
        "integrity_check failed"))
    assert not _is_corruption(sqlite3.OperationalError(
        "attempt to write a readonly database"))
    assert not _is_corruption(sqlite3.OperationalError(
        "disk I/O error"))


@pytest.mark.skipif(os.name != "posix", reason="POSIX modes only")
def test_store_chmod_private(tmp_path):
    path = tmp_path / "newdir" / "vec.db"
    store = SqliteVecStore(str(path))
    doc = Document(id="a", text="payment",
                   metadata={"path": "/a", "httpMethod": "POST"})
    store.sync([IndexedDocument(doc, (1.0, 0.0))], {"a"}, "fp",
               "ollama|m|base")
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert stat.S_IMODE(path.parent.stat().st_mode) == 0o700
    store.close()


def test_quarantine_byte_cap_prunes_older_sets(tmp_path):
    path = tmp_path / "vec.db"
    store = SqliteVecStore(str(path), quarantine_retention=5,
                           quarantine_max_bytes=150)
    for index, size in enumerate((100, 100, 100)):
        quarantined = tmp_path / f"vec.db.quarantined-set{index}"
        quarantined.write_bytes(b"x" * size)
        os.utime(quarantined, (1000 + index, 1000 + index))
    store._prune_quarantines()
    remaining = sorted(p.name for p in tmp_path.glob(
        "vec.db.quarantined-*"))
    # Newest always kept; byte cap prunes the rest.
    assert remaining == ["vec.db.quarantined-set2"]


# 4. Context budget, output tokens, catalogue/cache/mock caps

def test_chat_context_budget_per_doc_truncation():
    retrieved = [
        RetrievedEndpoint("POST", "/a", "a" * 1000, 0.9, "local"),
        RetrievedEndpoint("GET", "/b", "b" * 1000, 0.8, "local"),
    ]
    context = _context(retrieved, max_chars=200)
    assert len(context) <= 200
    assert context.startswith("a")
    assert "b" in context  # second doc not crowded out
    assert "truncated" in context
    assert _context(retrieved[:1], max_chars=5000) == "a" * 1000


def test_max_output_tokens_sent_per_provider(fake):
    openai = OpenAiCompatibleClient(
        Side("openai", "gpt-4o-mini", "https://api.openai.com/v1",
             api_key="k"), 30, fake.transport, max_output_tokens=123)
    asyncio.run(openai.complete("S {context}", "C", "Q"))
    payload = json.loads(fake.requests[-1].content)
    assert payload["max_tokens"] == 123

    ollama = OllamaClient(
        Side("ollama", "llama3.2", "http://localhost:11434"),
        30, fake.transport, max_output_tokens=77)
    asyncio.run(ollama.complete("S {context}", "C", "Q"))
    payload = json.loads(fake.requests[-1].content)
    assert payload["options"]["num_predict"] == 77


def test_catalogue_parser_caps():
    body = json.dumps({"data": [{"id": f"model-{i}"}
                                 for i in range(1500)]
                       + [{"id": "x" * 500}]})
    models = catalog_parsers.parse_openai_compatible(body, "OpenAI")
    assert len(models) == catalog_parsers.MAX_MODELS_PER_PAGE
    gemini_body = json.dumps({"models": [{
        "name": "models/gemini-x",
        "displayName": "d" * 500,
        "description": "e" * 5000,
        "supportedGenerationMethods": ["generateContent"] * 50,
    }], "nextPageToken": "t" * 5000})
    with pytest.raises(ApiError):
        catalog_parsers.parse_gemini_page(gemini_body)
    models, token = catalog_parsers.parse_gemini_page(json.dumps(
        {"models": json.loads(gemini_body)["models"]}))
    assert len(models[0]["displayName"]) <= 200
    assert len(models[0]["description"]) <= 1000
    assert len(models[0]["supportedMethods"]) <= 20
    assert token is None


def test_embedding_cache_byte_budget():
    async def run():
        # dim 10 -> 10*8+128 = 208 estimated bytes per entry.
        cache = EmbeddingCache(max_entries=100, max_bytes=208 * 2)
        from apiscope_ai.providers.base import EmbedResult

        async def embed():
            return EmbedResult(vector=[1.0] * 10)

        for text in ("one", "two", "three"):
            await cache.get_or_embed("identity", text, embed)
        assert len(cache) <= 2
        assert cache.estimated_bytes <= 208 * 2

    asyncio.run(run())


def test_mock_endpoint_parse_caps():
    endpoint = parse_endpoint({
        "path": "/x", "httpMethod": "POST",
        "requiredQueryParams": [f"p{i}" for i in range(500)],
        "headerParams": [{"name": f"H{i}"} for i in range(500)],
        "requestBodyType": "Body",
        "requestBodyFields": [
            {"name": f"f{i}", "type": "String",
             "constraints": ["Size(min=1)"] * 50,
             "fields": [{"name": f"g{j}"} for j in range(50)]}
            for i in range(50)],
    })
    assert len(endpoint.required_query_params) == 100
    assert len(endpoint.header_params) == 100
    total = 0
    stack = list(endpoint.request_body_fields)
    while stack:
        field = stack.pop()
        total += 1
        assert len(field.constraints) <= 5
        stack.extend(field.fields)
    assert total <= 200


# 5. Base-URL validation, env caps, startup validation

def test_base_url_validation_and_http_warning(caplog):
    assert base_url_problem("https://api.openai.com/v1", "openai") \
        is None
    assert base_url_problem("ftp://x.test", "openai")
    assert base_url_problem("https://", "openai")
    assert base_url_problem("https://user:pass@x.test/v1", "openai")
    assert base_url_problem("", "openai")

    settings = Settings.from_env({
        "APISCOPE_LLM_PROVIDER": "openai",
        "OPENAI_API_KEY": "k",
        "APISCOPE_LLM_BASE_URL": "https://user:pass@x.test/v1"})
    sides = resolve_sides(settings)
    assert not sides.chat.usable
    assert "username or password" in sides.chat.problem

    runtime = RuntimeLlmConfig(settings, UsageRecorder())
    with pytest.raises(LlmConfigError):
        runtime.apply_chat("openai", None, "entered-key")

    http_settings = Settings.from_env({
        "APISCOPE_LLM_PROVIDER": "openai",
        "OPENAI_API_KEY": "k",
        "APISCOPE_LLM_BASE_URL": "http://proxy.test/v1"})
    with caplog.at_level(logging.WARNING):
        resolve_sides(http_settings)
    assert "without encryption" in caplog.text


def test_env_string_length_caps_and_startup_warnings(caplog):
    with pytest.raises(ValueError, match="APISCOPE_LLM_CHAT_MODEL"):
        Settings.from_env({"APISCOPE_LLM_CHAT_MODEL": "m" * 201})
    with pytest.raises(ValueError, match="OPENAI_API_KEY"):
        Settings.from_env({"OPENAI_API_KEY": "k" * 4097})
    settings = Settings.from_env({
        "APISCOPE_LLM_PROVIDER": "bogus",
        "APISCOPE_SYSTEM_PROMPT": "no placeholder here"})
    runtime = RuntimeLlmConfig(settings, UsageRecorder())
    with caplog.at_level(logging.WARNING):
        _startup_validation_warnings(settings, runtime)
    assert "Invalid APISCOPE_LLM_PROVIDER" in caplog.text
    assert "{context}" in caplog.text


# 6. CPU off the event loop (thread-safe scorer)

def test_keyword_scorer_concurrent_threads():
    docs = [Document(id=f"d{i}", text=f"payment refund {i}",
                     metadata={"path": "/api/payments",
                               "httpMethod": "POST"})
            for i in range(20)]
    scorer = KeywordScorer()
    results = []

    def score():
        results.append(scorer.score("payment refund", docs))

    threads = [threading.Thread(target=score) for _ in range(8)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    assert all(len(result) == 20 for result in results)


# 7. Headers, disconnect sentinel, Groq parity, store degrade

def test_retry_after_and_www_authenticate(make_client):
    client = make_client({"APISCOPE_AI_TOKEN": "secret-token"})
    response = client.get("/internal/v1/index")
    assert response.status_code == 401
    assert "www-authenticate" in response.headers

    unconfigured = make_client({"APISCOPE_LLM_PROVIDER": ""})
    response = unconfigured.post(
        "/internal/v1/chat", json={"question": "payments?"})
    assert response.status_code == 503
    assert response.headers.get("retry-after") == "5"


def test_disconnect_during_body_aborts_dispatch():
    called = []

    async def handler(request):
        called.append(request)
        return Response.json({"ok": True})

    router = Router()
    router.add("POST", "/internal/v1/chat", handler)
    app = AsgiApp(router, token=None, max_body_bytes=1024,
                  metrics=Metrics(),
                  on_startup=lambda: asyncio.sleep(0),
                  on_shutdown=lambda: asyncio.sleep(0))
    sent = []

    async def receive():
        return {"type": "http.disconnect"}

    async def send(message):
        sent.append(message)

    asyncio.run(app(
        {"type": "http", "method": "POST",
         "path": "/internal/v1/chat", "query_string": b"",
         "headers": []}, receive, send))
    assert called == []
    assert sent == []


def test_groq_embed_signature_parity():
    params = inspect.signature(GroqClient.embed).parameters
    assert "bypass_cache" in params
    client = GroqClient(
        Side("groq", "llama-3.3-70b-versatile",
             "https://api.groq.com/openai/v1", api_key="k"), 30)
    with pytest.raises(ProviderError):
        asyncio.run(client.embed("text", bypass_cache=True))


def test_store_query_error_degrades_to_keyword():
    class Runtime:
        def embedding_snapshot(self):
            return Side("ollama", "m", "http://localhost:11434"), None

    class BrokenStore:
        def load(self, identity):
            raise AssertionError

        def sync(self, *args):
            pass

        def query(self, vector, limit):
            raise StoreError("store unavailable")

        def close(self):
            pass

    index = IndexService(Runtime(), BrokenStore())
    doc = Document(id="a", text="payment",
                   metadata={"path": "/a", "httpMethod": "POST"})
    index._loading = False
    index._indexed = [IndexedDocument(doc, (1.0, 0.0))]
    index._vector_identity = "ollama|m|http://localhost:11434"
    result = asyncio.run(index.query_similar(
        [1.0, 0.0], 5,
        expected_identity="ollama|m|http://localhost:11434"))
    assert result == []  # keyword-only, not a crash


# 8. Wheelhouse redaction + stale cleanup

def test_wheelhouse_redaction_and_stale_cleanup(tmp_path):
    spec = importlib.util.spec_from_file_location(
        "build_wheelhouse",
        Path(__file__).parent.parent / "tools" / "build_wheelhouse.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    shown = module.redacted_command([
        "pip", "download", "--index-url",
        "https://user:s3cret@pypi.example/simple?token=abc"])
    assert "s3cret" not in shown
    assert "token=abc" not in shown
    assert "pypi.example" in shown
    stale = tmp_path / "old-1.0-py3-none-any.whl"
    stale.write_bytes(b"wheel")
    keep = tmp_path / "notes.txt"
    keep.write_text("keep")
    assert module.clean_stale_wheels(tmp_path) == 1
    assert not stale.exists()
    assert keep.exists()


# 9. Metrics queue depth + index state (additive)

def test_metrics_queue_depth_and_index_state(make_client):
    client = make_client()
    sync_documents(client, [make_document()])
    payload = client.get("/internal/v1/metrics").json()
    assert payload["indexState"] == payload["index"]["state"]
    assert payload["queue"]["providerMaxConcurrency"] == 8
    assert payload["queue"]["providerWaiting"] == 0
    assert payload["queue"]["indexPending"] in (0, 1)
    assert "http" in payload and "provider" in payload
