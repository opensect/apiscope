"""Regression tests for the audit fix batch (H1-H6, M1-M17, LOW)."""

from __future__ import annotations

import asyncio
import json
import sqlite3
import time
from pathlib import Path

import httpx
import pytest

from apiscope_ai.api.schemas import parse_json_body
from apiscope_ai.errors import ApiError
from apiscope_ai.index.documents import Document, IndexedDocument, fingerprint
from apiscope_ai.index.service import IndexService
from apiscope_ai.index.store import LoadedStore, SqliteVecStore, StoreError
from apiscope_ai.llm import catalog_parsers
from apiscope_ai.llm.catalog_http import ModelCatalogError
from apiscope_ai.llm.catalogue_cache import CatalogueCache
from apiscope_ai.llm.embedding_cache import CachingEmbeddingClient, EmbeddingCache
from apiscope_ai.llm.usage import UsageRecorder, UsageRecordingChatClient
from apiscope_ai.mock import parser as mock_parser
from apiscope_ai.mock import prompt as mock_prompt
from apiscope_ai.mock.endpoint import parse_endpoint
from apiscope_ai.observability import clean_log_value
from apiscope_ai.providers.base import (
    EmbedResult, ProviderError, Side, StreamChunk, Tokens, validate_vector)
from apiscope_ai.providers.openai import create_client as openai_client
from apiscope_ai.retrieval.keyword import KeywordScorer
from apiscope_ai.retrieval.service import RetrievalService
from apiscope_ai.llm.runtime_config import RuntimeLlmConfig
from apiscope_ai.settings import Settings, is_loopback_host, non_loopback_warning
from apiscope_ai.transport import SharedHttpClient, TransportError
from conftest import make_document, sync_documents, wait_for_state


# -- H1: catalogue key/base pairing ------------------------------------

def test_h1_generic_key_never_sent_to_other_provider(make_client, fake):
    client = make_client(env={
        "APISCOPE_LLM_API_KEY": "generic-key-value",
        "APISCOPE_LLM_BASE_URL": "http://custom.example:9999",
    })  # ollama selected; generic key/base belong to ollama selection
    response = client.get("/internal/v1/models?provider=openai")
    assert response.status_code == 503
    assert not any("generic-key-value" in str(r.headers)
                   for r in fake.requests)
    assert not any(r.url.host == "custom.example" for r in fake.requests)


def test_h1_runtime_key_not_sent_to_initial_side_host(make_client, fake):
    client = make_client(env={
        "APISCOPE_LLM_BASE_URL": "http://ollama-custom:11434"})
    applied = client.post("/internal/v1/config/chat", json={
        "provider": "openai", "apiKey": "runtime-openai-key"})
    assert applied.status_code == 200
    response = client.get("/internal/v1/models?provider=openai")
    assert response.status_code == 200
    request = fake.requests[-1]
    assert request.url.host == "api.openai.com"
    assert request.headers["Authorization"] == "Bearer runtime-openai-key"


def test_h1_entered_key_uses_requested_provider_base(make_client, fake):
    client = make_client(env={
        "APISCOPE_LLM_PROVIDER": "openai",
        "APISCOPE_LLM_API_KEY": "generic-openai-key",
        "APISCOPE_LLM_BASE_URL": "http://custom.example:9999",
    })
    response = client.post("/internal/v1/models", json={
        "provider": "gemini", "apiKey": "entered-gemini-key"})
    assert response.status_code == 200
    request = fake.requests[-1]
    assert request.url.host == "generativelanguage.googleapis.com"
    assert request.headers["x-goog-api-key"] == "entered-gemini-key"


def test_h1_ollama_catalogue_ignores_other_provider_base(make_client, fake):
    client = make_client(env={
        "APISCOPE_LLM_PROVIDER": "openai",
        "APISCOPE_LLM_API_KEY": "generic-openai-key",
        "APISCOPE_LLM_BASE_URL": "http://custom.example:9999",
    })
    response = client.get("/internal/v1/models?provider=ollama")
    assert response.status_code == 200
    assert fake.requests[-1].url.host == "localhost"


# -- H2 / LOW: bind warning + settings validation -----------------------

def test_h2_non_loopback_without_token_warns():
    assert non_loopback_warning(
        Settings.from_env({"APISCOPE_AI_HOST": "0.0.0.0"}))
    assert non_loopback_warning(
        Settings.from_env({"APISCOPE_AI_HOST": "192.168.1.5"})) 
    assert non_loopback_warning(Settings.from_env({})) is None
    assert non_loopback_warning(Settings.from_env({
        "APISCOPE_AI_HOST": "0.0.0.0",
        "APISCOPE_AI_TOKEN": "a-token"})) is None
    assert is_loopback_host("127.0.0.2")
    assert is_loopback_host("::1")
    assert not is_loopback_host("example.com")


def test_low_settings_out_of_range_is_error_not_clamp():
    with pytest.raises(ValueError, match="APISCOPE_AI_PORT"):
        Settings.from_env({"APISCOPE_AI_PORT": "70000"})
    with pytest.raises(ValueError, match="APISCOPE_LLM_TIMEOUT_SECONDS"):
        Settings.from_env({"APISCOPE_LLM_TIMEOUT_SECONDS": "0"})


# -- index stubs ---------------------------------------------------------

class StubEmbedder:
    provider = "ollama"
    model = "embed-model"

    def __init__(self):
        self.calls = []
        self.delay = 0.0
        self.fail_texts = set()
        self.active = 0
        self.max_active = 0
        self.cancelled = 0

    async def embed(self, text, record_tokens=True, bypass_cache=False):
        self.calls.append(text)
        self.active += 1
        self.max_active = max(self.max_active, self.active)
        try:
            if text in self.fail_texts:
                raise RuntimeError("embed down")
            if self.delay:
                await asyncio.sleep(self.delay)
            return EmbedResult(vector=[1.0, float(len(text) % 7) + 1.0])
        except asyncio.CancelledError:
            self.cancelled += 1
            raise
        finally:
            self.active -= 1


class StubRuntime:
    def __init__(self, embedder):
        self._embedder = embedder
        self.side = Side(provider="ollama", model="embed-model",
                         base_url="http://localhost:11434")

    def embedding_snapshot(self):
        return self.side, self._embedder

    def embedding_identity(self):
        return self.side.identity()

    def embedding_problem(self):
        return None

    def chat_index_view(self):
        return {}

    def embedding_index_view(self):
        return {}


class StubStore:
    def __init__(self):
        self.sync_calls = []
        self.fail_next = 0
        self.load_error = None

    def load(self, identity):
        if self.load_error is not None:
            error, self.load_error = self.load_error, None
            raise error
        return LoadedStore(trusted=[], retained=[], fingerprint=None)

    def sync(self, indexed, changed_ids, fp, identity):
        self.sync_calls.append((list(indexed), set(changed_ids), fp, identity))
        if self.fail_next:
            self.fail_next -= 1
            raise StoreError("Could not save the vector database.")

    def query(self, vector, limit):
        return None

    def close(self):
        pass


def doc(doc_id="d1", text="payment create", path="/api/payments"):
    return Document(id=doc_id, text=text,
                    metadata={"path": path, "httpMethod": "POST"})


async def wait_state(index, state, timeout=5.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if index.state == state:
            return
        await asyncio.sleep(0.01)
    raise AssertionError(f"state never {state}: {index.state} {index.status()}")


def test_h3_persist_failure_restores_state_including_empty():
    async def run():
        embedder, store = StubEmbedder(), StubStore()
        index = IndexService(StubRuntime(embedder), store)
        await index.start()
        index.sync([doc()], "supplied")
        await wait_state(index, "ready")
        first_fp = index._indexed_fingerprint
        store.fail_next = 1
        index.sync([doc(text="payment refund changed")], "supplied")
        await wait_state(index, "failed")
        # Previous indexed set + fingerprint + identity restored.
        assert [d.document.text for d in index.indexed_documents()] == \
            ["payment create"]
        assert index._indexed_fingerprint == first_fp
        # Empty-sync persist failure also restores.
        store.fail_next = 1
        index.sync([], None)
        await wait_state(index, "failed")
        assert len(index.indexed_documents()) == 1
        assert index._indexed_fingerprint == first_fp
        await index.stop()
    asyncio.run(run())


def test_h4_worker_survives_and_restarts():
    async def run():
        embedder, store = StubEmbedder(), StubStore()
        store.load_error = RuntimeError("boom")
        index = IndexService(StubRuntime(embedder), store)
        await index.start()
        await wait_state(index, "failed")
        index.sync([doc()], None)
        await wait_state(index, "ready")
        await index.stop()
        await index.start()  # start-after-stop
        index.sync([doc(text="payment refund")], None)
        await wait_state(index, "ready")
        # Stop mid-job: restart requeues the retained set itself.
        embedder.delay = 0.3
        index.sync([doc(text="payment slow restart")], None)
        await asyncio.sleep(0.05)
        await index.stop()
        embedder.delay = 0.0
        await index.start()
        await wait_state(index, "ready")
        assert index.indexed_documents()[0].document.text == \
            "payment slow restart"
        await index.stop()
    asyncio.run(run())


def test_m1_fingerprint_metadata_and_supplied_untrusted():
    assert fingerprint([doc(path="/a")]) != fingerprint([doc(path="/b")])

    async def run():
        embedder, store = StubEmbedder(), StubStore()
        index = IndexService(StubRuntime(embedder), store)
        await index.start()
        index.sync([doc()], "same-supplied")
        await wait_state(index, "ready")
        calls = len(embedder.calls)
        # Metadata-only change, same supplied fingerprint: not skipped.
        index.sync([doc(path="/api/refunds")], "same-supplied")
        await wait_state(index, "ready")
        assert index.indexed_documents()[0].document.path == "/api/refunds"
        assert len(store.sync_calls) >= 2
        # Different text, same supplied fingerprint: re-embedded.
        index.sync([doc(text="totally different text")], "same-supplied")
        await wait_state(index, "ready")
        assert len(embedder.calls) > calls
        await index.stop()
    asyncio.run(run())


def test_m3_bounded_parallel_embedding_order_and_failure():
    async def run():
        embedder, store = StubEmbedder(), StubStore()
        embedder.delay = 0.05
        index = IndexService(StubRuntime(embedder), store,
                             embedding_concurrency=3)
        await index.start()
        docs = [doc(f"d{i}", f"payment text {i}") for i in range(6)]
        index.sync(docs, None)
        await wait_state(index, "ready")
        assert [d.document.id for d in index.indexed_documents()] == \
            [d.id for d in docs]
        assert 1 < embedder.max_active <= 3
        # First failure cancels the rest; nothing partial is indexed.
        embedder.delay = 0.5
        embedder.fail_texts = {"payment boom"}
        index.sync([doc("x1", "payment boom"),
                    doc("x2", "payment slow one"),
                    doc("x3", "payment slow two")], None)
        started = time.time()
        await wait_state(index, "failed")
        assert time.time() - started < 0.45
        assert embedder.cancelled >= 1
        assert len(index.indexed_documents()) == 6
        await index.stop()
    asyncio.run(run())


# -- H5 retrieval identity ------------------------------------------------

def test_h5_retrieval_skips_vector_on_identity_mismatch(tmp_path, fake):
    settings = Settings.from_env({"APISCOPE_LLM_PROVIDER": "ollama"})
    runtime = RuntimeLlmConfig(settings, UsageRecorder(),
                               transport=fake.transport)
    item = make_document()
    indexed = [IndexedDocument(
        document=Document(id=item["id"], text=item["text"],
                          metadata=item["metadata"]),
        vector=tuple([1.0] * 8))]
    result = asyncio.run(RetrievalService(settings, runtime).retrieve(
        "create payment", indexed,
        expected_identity="openai|other|https://example.com"))
    assert fake.count("/api/embed") == 0  # never embedded wrong-space
    assert result  # keyword retrieval still answers


# -- H6 transport caps ------------------------------------------------------

def test_h6_post_and_stream_caps():
    async def run():
        big = httpx.MockTransport(
            lambda request: httpx.Response(200, content=b"x" * 5000))
        http = SharedHttpClient(transport=big, max_response_bytes=1000)
        with pytest.raises(TransportError) as raised:
            await http.post("http://x.test/", json={}, headers={},
                            timeout_seconds=5, label="t")
        assert raised.value.kind == "too_large"

        line = httpx.MockTransport(
            lambda request: httpx.Response(200, content=b"y" * 5000))
        http = SharedHttpClient(transport=line,
                                max_stream_line_bytes=1000,
                                max_stream_total_bytes=100000)
        with pytest.raises(TransportError):
            async with http.stream("POST", "http://x.test/", json={},
                                   headers={}, timeout_seconds=5,
                                   label="t") as resp:
                async for _ in resp.aiter_lines():
                    pass

        total = httpx.MockTransport(
            lambda request: httpx.Response(
                200, content=b"a\n" * 3000))
        http = SharedHttpClient(transport=total,
                                max_stream_line_bytes=1000,
                                max_stream_total_bytes=1000)
        with pytest.raises(TransportError):
            async with http.stream("POST", "http://x.test/", json={},
                                   headers={}, timeout_seconds=5,
                                   label="t") as resp:
                async for _ in resp.aiter_lines():
                    pass
    asyncio.run(run())


def test_m15_transport_close_terminal_and_reopen(fake):
    async def run():
        http = SharedHttpClient(transport=fake.transport)
        await http.aclose()
        with pytest.raises(TransportError) as raised:
            await http.post("http://localhost:11434/api/embed",
                            json={"model": "m", "input": "payment"},
                            headers={}, timeout_seconds=5, label="t")
        assert raised.value.kind == "closed"
        http.reopen()
        response = await http.post(
            "http://localhost:11434/api/embed",
            json={"model": "m", "input": "payment"},
            headers={}, timeout_seconds=5, label="t")
        assert response.status_code == 200
        await http.aclose()
    asyncio.run(run())


# -- M2 keyword snapshot -----------------------------------------------------

def test_m2_keyword_metadata_key_and_hash_cache(monkeypatch):
    import apiscope_ai.index.documents as documents_module
    calls = []
    real = documents_module.text_hash
    monkeypatch.setattr(documents_module, "text_hash",
                        lambda text: calls.append(text) or real(text))
    document = doc()
    assert document.hash == document.hash
    assert len(calls) == 1  # cached, not rehashed per access/query

    scorer = KeywordScorer()
    payment_doc = Document(id="d", text="endpoint summary",
                           metadata={"path": "/payments"})
    user_doc = Document(id="d", text="endpoint summary",
                        metadata={"path": "/users"})
    assert scorer.score("payments", [payment_doc])
    assert scorer.score("payments", [user_doc]) == []  # metadata rebuild


# -- M5 cache leader cancellation ---------------------------------------------

def test_m5_catalogue_cache_leader_cancellation():
    async def run():
        cache = CatalogueCache(ttl_seconds=60)
        fetches = 0

        async def fetch():
            nonlocal fetches
            fetches += 1
            await asyncio.sleep(0.05)
            return [{"id": "m1"}]

        leader = asyncio.ensure_future(cache.get_or_fetch(("k",), fetch))
        await asyncio.sleep(0.01)
        leader.cancel()
        with pytest.raises(asyncio.CancelledError):
            await leader
        await asyncio.sleep(0.08)  # fetch completes in background
        assert await cache.get_or_fetch(("k",), fetch) == [{"id": "m1"}]
        assert fetches == 1  # cached despite leader cancellation
    asyncio.run(run())


def test_m5_embedding_cache_leader_cancellation():
    async def run():
        cache = EmbeddingCache(max_entries=8)
        calls = 0

        async def embed():
            nonlocal calls
            calls += 1
            await asyncio.sleep(0.05)
            return EmbedResult(vector=[1.0, 0.0])

        leader = asyncio.ensure_future(
            cache.get_or_embed("id", "text", embed))
        await asyncio.sleep(0.01)
        leader.cancel()
        with pytest.raises(asyncio.CancelledError):
            await leader
        await asyncio.sleep(0.08)
        result = await cache.get_or_embed("id", "text", embed)
        assert result.vector == [1.0, 0.0]
        assert calls == 1
    asyncio.run(run())


# -- M6 stream attribution ------------------------------------------------------

def test_m6_concurrent_streams_keep_own_tokens():
    def handler(request):
        payload = json.loads(request.content)
        question = payload["messages"][1]["content"]
        total = len(question)
        chunks = [
            "data: " + json.dumps(
                {"choices": [{"delta": {"content": question}}]}),
            "data: " + json.dumps(
                {"choices": [], "usage": {"prompt_tokens": total,
                                          "completion_tokens": 1,
                                          "total_tokens": total + 1}}),
            "data: [DONE]",
        ]
        return httpx.Response(200, content="\n\n".join(chunks),
                              headers={"Content-Type": "text/event-stream"})

    client = openai_client(
        Side(provider="openai", model="gpt-4o-mini",
             base_url="https://api.openai.com/v1", api_key="k"),
        30, httpx.MockTransport(handler))

    async def collect(question):
        return [chunk async for chunk in
                client.stream("S {context}", "C", question)]

    async def run():
        return await asyncio.gather(collect("abc"), collect("abcdefgh"))

    first, second = asyncio.run(run())
    assert [c.tokens.total for c in first if c.tokens] == [4]
    assert [c.tokens.total for c in second if c.tokens] == [9]
    assert not hasattr(client, "last_stream_tokens")


# -- M7 usage ---------------------------------------------------------------------

def test_m7_usage_clamp_per_field_and_cap():
    recorder = UsageRecorder(max_entries=3)
    recorder.record_success("p", "m", "chat",
                            Tokens(prompt=-5, completion=None,
                                   total=10 ** 30))
    entry = recorder.snapshot()["entries"][0]
    assert entry["promptTokens"] == 0
    assert entry["completionTokens"] is None  # never reported
    assert entry["totalTokens"] == 10 ** 12
    for i in range(10):
        recorder.record_success(f"p{i}", "m", "chat", None)
        recorder.record_success(f"e{i}", "m", "embedding", None)
    assert len(recorder.snapshot()["entries"]) <= 3


def test_m7_cancellation_not_recorded_as_error():
    recorder = UsageRecorder()

    class Delegate:
        provider = "p"
        model = "m"

        async def complete(self, *args):
            raise asyncio.CancelledError()

        async def stream(self, *args):
            yield StreamChunk(text="x")
            raise asyncio.CancelledError()

    client = UsageRecordingChatClient(Delegate(), recorder)

    async def run():
        with pytest.raises(asyncio.CancelledError):
            await client.complete("s", "c", "q")
        with pytest.raises(asyncio.CancelledError):
            async for _ in client.stream("s", "c", "q"):
                pass

    asyncio.run(run())
    assert recorder.snapshot()["entries"] == []


def test_m7_coalesced_tokens_and_bypass_refresh():
    async def run():
        recorder = UsageRecorder()
        calls = []

        class Delegate:
            provider = "p"
            model = "m"

            async def embed(self, text, record_tokens=True):
                calls.append(text)
                await asyncio.sleep(0.02)
                return EmbedResult(
                    vector=[float(len(calls)), 1.0],
                    tokens=Tokens(prompt=3, total=3))

            def record_coalesced(self, tokens):
                recorder.record_success("p", "m", "embedding", tokens)

        cache = EmbeddingCache(max_entries=8)
        client = CachingEmbeddingClient(Delegate(), cache, "identity")
        # Leader does not record tokens; follower does: attributed once.
        leader, follower = await asyncio.gather(
            client.embed("same", record_tokens=False),
            client.embed("same", record_tokens=True))
        assert leader.vector == follower.vector
        entry = recorder.snapshot()["entries"][0]
        assert entry["requests"] == 1 and entry["promptTokens"] == 3
        # Bypass re-embeds and refreshes the cache.
        fresh = await client.embed("same", bypass_cache=True)
        assert fresh.vector[0] == 2.0
        again = await client.embed("same")
        assert again.vector[0] == 2.0  # refreshed, no third call
        assert len(calls) == 2
    asyncio.run(run())


# -- M8 vectors / numeric overflow -------------------------------------------------

def test_m8_vector_validation():
    for bad in ([float("nan"), 1.0], [float("inf"), 1.0], [0.0, 0.0],
                [1.0] * 20000, [], ["x"], [True, 1.0]):
        with pytest.raises(ProviderError):
            validate_vector(bad, "p")
    assert validate_vector([1, 0], "p") == [1.0, 0.0]


def test_m8_catalogue_and_mock_numeric_overflow():
    models, _ = catalog_parsers.parse_gemini_page(json.dumps({"models": [{
        "name": "models/m", "inputTokenLimit": 10 ** 40,
        "outputTokenLimit": -3,
        "supportedGenerationMethods": ["generateContent"]}]}))
    assert models[0]["inputTokenLimit"] is None
    assert models[0]["outputTokenLimit"] is None

    endpoint = parse_endpoint({
        "path": "/x", "httpMethod": "POST", "requestBodyType": "R",
        "requestBodyFields": [
            {"name": "amount", "type": "long",
             "constraints": ["Max(value=999999999999999999999)"]},
            {"name": "ratio", "type": "double", "constraints": []},
        ]})
    parsed = mock_parser.parse(json.dumps({"body": {
        "amount": 10 ** 40, "ratio": float("inf")}}), endpoint)
    assert parsed["body"] == {}


# -- M9 recursion ---------------------------------------------------------------------

def test_m9_recursion_errors_caught():
    deep = b'{"a":' * 30000 + b"1" + b"}" * 30000
    with pytest.raises(ApiError):
        parse_json_body(deep)
    endpoint = parse_endpoint({"path": "/x", "httpMethod": "GET"})
    assert mock_parser.parse(deep.decode(), endpoint) is None
    with pytest.raises(ModelCatalogError):
        catalog_parsers.parse_ollama(deep.decode())


# -- M10 mock ---------------------------------------------------------------------------

def _endpoint(fields, **extra):
    raw = {"path": "/x", "httpMethod": "POST", "requestBodyType": "R",
           "requestBodyFields": fields}
    raw.update(extra)
    return parse_endpoint(raw)


def test_m10_depth_six_nested_field():
    field = {"name": "leaf", "type": "String"}
    for name in ("e", "d", "c", "b", "a"):
        field = {"name": name, "type": "Nested", "fields": [field]}
    endpoint = _endpoint([field])
    body = {"a": {"b": {"c": {"d": {"e": {"leaf": "value"}}}}}}
    parsed = mock_parser.parse(json.dumps({"body": body}), endpoint)
    assert parsed["body"] == body


def test_m10_header_crlf_and_name_validation():
    endpoint = _endpoint([], headerParams=[
        {"name": "X-Good", "required": False},
        {"name": "Bad Name\r\nInjected: 1", "required": False}])
    parsed = mock_parser.parse(json.dumps({"headers": {
        "X-Good": "value\r\nInjected: evil",
        "Bad Name\r\nInjected: 1": "x",
        "Content-Type": "application/json\r\nX-Evil: 1",
    }}), endpoint)
    assert "\r" not in json.dumps(parsed["headers"])
    assert "\n" not in json.dumps(parsed["headers"])
    assert set(parsed["headers"]) == {"X-Good", "Content-Type"}


def test_m10_type_name_false_positives_and_secrets():
    endpoint = _endpoint([
        {"name": "settings", "type": "Settings"},
        {"name": "view", "type": "ListView"},
        {"name": "tree", "type": "Maple"},
        {"name": "sessionId", "type": "String"},
        {"name": "jwt", "type": "String"},
        {"name": "otp", "type": "String"},
        {"name": "cookie", "type": "String"},
        {"name": "credentials", "type": "Credentials", "fields": [
            {"name": "value", "type": "String"},
            {"name": "nested", "type": "Nested", "fields": [
                {"name": "deep", "type": "String"}]}]},
    ])
    parsed = mock_parser.parse(json.dumps({"body": {
        "settings": "plain", "view": "plain", "tree": "plain",
        "sessionId": "real-session", "jwt": "real-jwt",
        "otp": "999999", "cookie": "real-cookie",
        "credentials": {"value": "real-secret",
                        "nested": {"deep": "real-deep"}},
    }}), endpoint)
    body = parsed["body"]
    assert body["settings"] == body["view"] == body["tree"] == "plain"
    text = json.dumps(body)
    for leaked in ("real-session", "real-jwt", "999999", "real-cookie",
                   "real-secret", "real-deep"):
        assert leaked not in text


def test_m10_prompt_size_caps():
    endpoint = _endpoint(
        [{"name": f"field{i}", "type": "String"} for i in range(500)],
        description="d" * 5000)
    context = mock_prompt.context(endpoint)
    assert len(context) <= mock_prompt.MAX_CONTEXT_CHARS + 20


# -- M11 catalogue parsing ----------------------------------------------------------------

def test_m11_malformed_root_and_capability_guessing():
    with pytest.raises(ModelCatalogError):
        catalog_parsers.parse_openai_compatible("[1,2]", "OpenAI")
    with pytest.raises(ModelCatalogError):
        catalog_parsers.parse_ollama('{"models": {"x": 1}}')
    models = catalog_parsers.parse_openai_compatible(json.dumps({"data": [
        {"id": "whisper-1"}, {"id": "text-embedding-3-small"},
        {"id": "gpt-4o-mini"}]}), "OpenAI")
    by_id = {m["id"]: m for m in models}
    assert by_id["whisper-1"]["chat"] is False
    assert by_id["text-embedding-3-small"]["embedding"] is True
    assert by_id["gpt-4o-mini"]["chat"] is True


def test_m11_gemini_dedupe_and_repeating_page(make_client, fake):
    fake.gemini_pages = [
        {"models": [{"name": "models/m1",
                     "supportedGenerationMethods": ["generateContent"]}],
         "nextPageToken": "page-2"},
        {"models": [{"name": "models/m1",
                     "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/m2",
                     "supportedGenerationMethods": ["embedContent"]}]},
    ]
    client = make_client(env={"GEMINI_API_KEY": "gemini-key"})
    body = client.get("/internal/v1/models?provider=gemini").json()
    assert [m["id"] for m in body["models"]] == ["m1", "m2"]


# -- M12 store --------------------------------------------------------------------------------

def _indexed(doc_id, vector):
    return IndexedDocument(
        document=Document(id=doc_id, text=f"text {doc_id}", metadata={}),
        vector=tuple(vector))


def test_m12_store_dimension_meta_quarantine_and_empty_sync(tmp_path):
    path = tmp_path / "vec.db"
    store = SqliteVecStore(str(path))
    store.sync([_indexed("a", [1.0, 0.0])], {"a"}, "fp1", "ollama|m|base")
    store.close()
    conn = sqlite3.connect(str(path))
    conn.execute("UPDATE meta SET value='not-a-number' "
                 "WHERE key='embedding_dimension'")
    conn.commit()
    conn.close()
    store = SqliteVecStore(str(path))
    loaded = store.load("ollama|m|base")
    assert loaded.recovered is True
    # Empty sync clears dimension meta and keeps its fingerprint.
    store.sync([_indexed("a", [1.0, 0.0])], {"a"}, "fp2", "ollama|m|base")
    store.sync([], set(), "fp-empty", "ollama|m|base")
    loaded = store.load("ollama|m|base")
    assert loaded.trusted == [] and loaded.fingerprint == "fp-empty"
    assert store.query([1.0, 0.0], 1) is None
    store.close()
    # Identity includes base URL.
    assert Side("ollama", "m", "http://a:1").identity() != \
        Side("ollama", "m", "http://b:1").identity()


def test_m12_store_mkdir_error_and_quarantine_retention(tmp_path):
    blocker = tmp_path / "blocker"
    blocker.write_text("file, not a directory")
    store = SqliteVecStore(str(blocker / "vec.db"))
    with pytest.raises(StoreError):
        store.load("ollama|m|base")

    path = tmp_path / "vec.db"
    for _ in range(4):
        path.write_bytes(b"garbage" * 64)
        (tmp_path / "vec.db-wal").write_bytes(b"wal")
        store = SqliteVecStore(str(path), quarantine_retention=2)
        assert store.load("ollama|m|base").recovered is True
        store.close()
    quarantined = list(tmp_path.glob("vec.db.quarantined-*"))
    mains = [q for q in quarantined if not q.name.endswith(("-wal", "-shm"))]
    assert len(mains) == 2  # retention cap, unique names
    assert not (tmp_path / "vec.db-wal").exists() or \
        (tmp_path / "vec.db-wal").stat().st_size != 3


# -- M13 SSE --------------------------------------------------------------------------------------

def test_m13_in_stream_error_surfaces():
    def handler(request):
        chunks = [
            "data: " + json.dumps(
                {"choices": [{"delta": {"content": "hi"}}]}),
            "data: " + json.dumps({"error": {"message": "boom"}}),
        ]
        return httpx.Response(200, content="\n\n".join(chunks),
                              headers={"Content-Type": "text/event-stream"})

    client = openai_client(
        Side(provider="openai", model="gpt-4o-mini",
             base_url="https://api.openai.com/v1", api_key="k"),
        30, httpx.MockTransport(handler))

    async def collect():
        return [chunk async for chunk in client.stream("S", "C", "Q")]

    with pytest.raises(ProviderError):
        asyncio.run(collect())


def test_m13_empty_stream_fallback(make_client, fake):
    fake.stream_tokens = []
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    response = client.post("/internal/v1/chat/stream",
                           json={"question": "How do I create a payment?"})
    assert response.status_code == 200
    assert "could not find a relevant endpoint" in response.text
    assert "event: done" in response.text


# -- M14 log injection --------------------------------------------------------------------------------

def test_m14_clean_log_value():
    assert clean_log_value("/x\r\nFAKE LOG") == "/x??FAKE LOG"
    assert clean_log_value("GET\x00") == "GET?"


# -- M17 / LOW dead code ---------------------------------------------------------------------------------

def test_m17_dockerfile_pinned_and_env_port():
    dockerfile = (Path(__file__).resolve().parents[1]
                  / "Dockerfile").read_text()
    assert "-r requirements-embedded.txt" in dockerfile
    assert "--no-deps" in dockerfile
    assert "APISCOPE_AI_PORT" in dockerfile.split("HEALTHCHECK")[1]


def test_low_dead_code_removed():
    from apiscope_ai.llm.sides import LlmSides, resolve_sides
    sides = resolve_sides(Settings.from_env(
        {"APISCOPE_LLM_PROVIDER": "ollama"}))
    assert not hasattr(sides, "chat_selected")
    assert not hasattr(sides.chat, "label")
    assert not hasattr(SqliteVecStore, "count")
    assert not hasattr(SqliteVecStore, "flush")
