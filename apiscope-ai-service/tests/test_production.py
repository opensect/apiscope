"""Production behaviour: ASGI semantics, caches, store, watchdog."""

import asyncio
import logging
import os

import httpx
import pytest

from apiscope_ai.index.documents import Document, IndexedDocument
from apiscope_ai.index.store import SqliteVecStore
from apiscope_ai.llm.embedding_cache import EmbeddingCache
from apiscope_ai.llm.runtime_config import RuntimeLlmConfig
from apiscope_ai.llm.usage import UsageRecorder
from apiscope_ai.providers.base import EmbedResult
from apiscope_ai.retrieval.service import RetrievalService
from apiscope_ai.settings import Settings, resolve_vector_db_path
from apiscope_ai.transport import SharedHttpClient
from apiscope_ai.watchdog import parent_alive, watch_parent
from conftest import fake_vector, make_document, sync_documents, \
    wait_for_state

TOKEN = {"X-APIScope-AI-Token": "test-token"}


# -- ASGI semantics -------------------------------------------------------


def test_validation_and_routing_shapes(make_client):
    client = make_client(env={"APISCOPE_AI_TOKEN": "test-token"})
    # Auth beats routing: unknown internal path without token is 401.
    assert client.get("/internal/v1/nope").status_code == 401
    response = client.get("/internal/v1/nope", headers=TOKEN)
    assert response.status_code == 404
    assert response.json() == {"error": "Not Found",
                               "kind": "client-error"}
    assert client.post("/health").status_code == 405
    assert client.get("/health/").status_code == 307

    bad_json = client.post("/internal/v1/chat", content=b"{not json",
                           headers={**TOKEN,
                                    "Content-Type": "application/json"})
    assert bad_json.status_code == 400
    assert bad_json.json()["kind"] == "validation"
    wrong_type = client.post("/internal/v1/chat",
                             json={"question": 123}, headers=TOKEN)
    assert wrong_type.status_code == 400
    assert "question" in wrong_type.json()["error"]
    empty = client.post("/internal/v1/chat", headers=TOKEN)
    assert empty.status_code == 400
    # Optional-body route: no body at all is fine.
    models = client.post("/internal/v1/models", headers=TOKEN)
    assert models.status_code == 200
    assert models.json()["provider"] == "ollama"


def test_correlation_id_echo_and_log(make_client, caplog):
    client = make_client()
    with caplog.at_level(logging.INFO, logger="apiscope_ai.http"):
        response = client.get(
            "/health", headers={"X-Correlation-ID": "java-req-42"})
    assert response.headers["x-correlation-id"] == "java-req-42"
    assert "correlation_id=java-req-42" in caplog.text
    # X-Request-ID accepted; unsafe values replaced, never echoed.
    response = client.get("/health",
                          headers={"X-Request-ID": "req-7"})
    assert response.headers["x-correlation-id"] == "req-7"
    response = client.get(
        "/health", headers={"X-Correlation-ID": "bad id\ninjected"})
    assert response.headers["x-correlation-id"] != "bad id\ninjected"
    assert "\n" not in response.headers["x-correlation-id"]


def test_payload_caps(make_client):
    client = make_client(env={"APISCOPE_AI_MAX_BODY_BYTES": "1024"})
    response = client.post("/internal/v1/chat",
                           json={"question": "x" * 2000})
    assert response.status_code == 413
    assert response.json()["kind"] == "payload-too-large"
    response = client.post(
        "/internal/v1/documents/sync",
        json={"documents": [make_document(),
                                    make_document("doc-2")]})
    assert response.status_code == 413


def test_readiness_and_metrics(make_client):
    client = make_client(env={"APISCOPE_AI_TOKEN": "test-token"})
    sync_documents(client, [make_document()], headers=TOKEN)
    wait_for_state(client, "ready", headers=TOKEN)
    ready = client.get("/ready")
    assert ready.status_code == 200
    assert ready.json()["status"] == "ready"
    assert client.get("/internal/v1/metrics").status_code == 401
    metrics = client.get("/internal/v1/metrics", headers=TOKEN).json()
    assert metrics["ready"] is True
    assert metrics["index"]["state"] == "ready"
    assert metrics["index"]["documentCount"] == 1
    assert metrics["http"]["requests"] >= 3
    assert metrics["provider"]["calls"] >= 1
    assert "latencyBucketsMs" in metrics["http"]


# -- caches / coalescing / semaphore --------------------------------------


def test_catalogue_cache_and_entered_key_never_cached(make_client, fake):
    client = make_client()
    client.get("/internal/v1/models?provider=ollama")
    client.get("/internal/v1/models?provider=ollama")
    assert fake.count("/api/tags") == 1  # second answer from TTL cache
    for _ in range(2):
        response = client.post("/internal/v1/models", json={
            "provider": "openai", "apiKey": "sk-entered"})
        assert response.status_code == 200
    assert fake.count("/models") == 2  # entered key: never cached


def test_embedding_cache_repeat_question(make_client, fake):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    for _ in range(2):
        response = client.post(
            "/internal/v1/chat",
            json={"question": "How do I create a payment?"})
        assert response.status_code == 200
    # 1 document embed + 1 query embed; the repeat question is cached.
    assert fake.count("/api/embed") == 2
    metrics = client.get("/internal/v1/metrics").json()
    assert metrics["embeddingCache"]["hits"] >= 1


def test_embedding_coalescing_and_failure_not_cached():
    calls = 0

    async def slow_embed():
        nonlocal calls
        calls += 1
        await asyncio.sleep(0.05)
        return EmbedResult(vector=[1.0, 0.0])

    async def run():
        cache = EmbeddingCache(max_entries=8)
        results = await asyncio.gather(*(
            cache.get_or_embed("id", "same text", slow_embed)
            for _ in range(5)))
        assert all(r.vector == [1.0, 0.0] for r in results)
        assert calls == 1  # five waiters, one provider call

        async def failing():
            raise RuntimeError("down")

        with pytest.raises(RuntimeError):
            await cache.get_or_embed("id", "other", failing)
        # Failure not cached: a retry reaches the provider again.
        result = await cache.get_or_embed("id", "other", slow_embed)
        assert result.vector == [1.0, 0.0]

    asyncio.run(run())


def test_provider_concurrency_semaphore():
    peak = 0
    active = 0

    class SlowTransport(httpx.AsyncBaseTransport):
        async def handle_async_request(self, request):
            nonlocal peak, active
            active += 1
            peak = max(peak, active)
            await asyncio.sleep(0.03)
            active -= 1
            return httpx.Response(200, json={})

    async def run():
        http = SharedHttpClient(transport=SlowTransport(),
                                max_concurrency=2)
        await asyncio.gather(*(
            http.post("http://provider.test/x", json={}, headers={},
                      timeout_seconds=5, label="test")
            for _ in range(6)))
        await http.aclose()

    asyncio.run(run())
    assert peak == 2


# -- watchdog / settings ----------------------------------------------------


def test_watchdog_logic():
    assert parent_alive(os.getpid()) is True
    assert parent_alive(1) is True  # never watch init

    def gone(pid, sig):
        raise ProcessLookupError

    def no_permission(pid, sig):
        raise PermissionError

    assert parent_alive(424242, kill=gone) is False
    assert parent_alive(424242, kill=no_permission) is True

    deaths = []
    states = iter([True, True, False])
    asyncio.run(watch_parent(424242, 0.01,
                             alive=lambda pid: next(states),
                             on_death=lambda: deaths.append(True)))
    assert deaths == [True]


def test_settings_paths_and_parent_validation():
    assert resolve_vector_db_path({}) == "./apiscope-vector-store.db"
    assert resolve_vector_db_path(
        {"APISCOPE_VECTOR_STORE_PATH": "/data/store.json"}) == \
        "/data/store.db"
    assert resolve_vector_db_path(
        {"APISCOPE_VECTOR_STORE_PATH": "/data/store.db"}) == \
        "/data/store.db"
    assert resolve_vector_db_path(
        {"APISCOPE_SQLITE_VEC_PATH": "/x/vec.db",
         "APISCOPE_VECTOR_STORE_PATH": "/data/store.json"}) == "/x/vec.db"
    with pytest.raises(ValueError, match="APISCOPE_PARENT_PID"):
        Settings.from_env({"APISCOPE_PARENT_PID": "not-a-pid"})
    settings = Settings.from_env({"APISCOPE_PARENT_PID": "1234"})
    assert settings.parent_pid == 1234
    assert settings.parent_poll_seconds == 2.0


# -- sqlite-vec store --------------------------------------------------------


def _indexed(doc_id, text, vector, service="local"):
    return IndexedDocument(
        document=Document(id=doc_id, text=text,
                          metadata={"path": f"/{doc_id}",
                                    "httpMethod": "GET",
                                    "serviceName": service}),
        vector=tuple(vector))


def test_store_upsert_query_delete_dimension(tmp_path):
    store = SqliteVecStore(str(tmp_path / "vec.db"))
    docs = [_indexed("a", "payment create", [1.0, 0.0]),
            _indexed("b", "user list", [0.0, 1.0]),
            _indexed("c", "payment refund", [0.9, 0.1])]
    store.sync(docs, {"a", "b", "c"}, "fp1", "ollama|model")
    assert len(store.load("ollama|model").trusted) == 3
    rows = store.query([1.0, 0.0], 2)
    assert [doc_id for doc_id, _ in rows] == ["a", "c"]
    assert rows[0][1] == pytest.approx(1.0)

    # Delete b, change a's text/vector, keep c untouched.
    updated = [_indexed("a", "payment create v2", [0.0, 1.0]), docs[2]]
    store.sync(updated, {"a"}, "fp2", "ollama|model")
    assert len(store.load("ollama|model").trusted) == 2
    loaded = store.load("ollama|model")
    assert {item.document.id for item in loaded.trusted} == {"a", "c"}
    assert loaded.fingerprint == "fp2"

    # Identity change: texts retained, vectors dropped.
    loaded = store.load("openai|other")
    assert loaded.trusted == []
    assert {doc.id for doc in loaded.retained} == {"a", "c"}
    assert store.query([1.0, 0.0], 2) is None

    # Dimension change recreates the vec table.
    resized = [_indexed("a", "payment create v2", [1.0, 0.0, 0.0]),
               _indexed("c", "payment refund", [0.0, 1.0, 0.0])]
    store.sync(resized, {"a", "c"}, "fp3", "openai|other")
    assert store.query([1.0, 0.0, 0.0], 1)[0][0] == "a"
    assert store.query([1.0, 0.0], 1) is None  # wrong dimension
    store.close()


def test_store_corruption_quarantine(tmp_path):
    path = tmp_path / "vec.db"
    path.write_bytes(b"garbage" * 128)
    store = SqliteVecStore(str(path))
    loaded = store.load("ollama|model")
    assert loaded.recovered is True
    assert loaded.trusted == [] and loaded.retained == []
    assert list(tmp_path.glob("vec.db.quarantined-*"))
    store.sync([_indexed("a", "payment", [1.0, 0.0])], {"a"},
               "fp", "ollama|model")
    assert len(store.load("ollama|model").trusted) == 1
    store.close()


def test_retrieval_knn_parity_with_in_memory(tmp_path, fake):
    raw = [make_document(),
           make_document("doc-2", method="GET", path="/api/users",
                         controller="UserController",
                         summary="List users", body_type="none",
                         body_fields="none"),
           make_document("doc-3", method="POST", path="/api/orders",
                         controller="OrderController",
                         summary="Create an order")]
    indexed = [IndexedDocument(
        document=Document(id=item["id"], text=item["text"],
                          metadata=item["metadata"]),
        vector=tuple(fake_vector(item["text"]))) for item in raw]
    store = SqliteVecStore(str(tmp_path / "vec.db"))
    store.sync(indexed, {item.document.id for item in indexed},
               "fp", "ollama|nomic-embed-text")

    class KnnIndex:
        async def query_similar(self, vector, limit,
                                expected_identity=None):
            rows = store.query(vector, limit)
            by_id = {item.document.id: item for item in indexed}
            return [(by_id[doc_id], sim) for doc_id, sim in rows]

    settings = Settings.from_env({"APISCOPE_LLM_PROVIDER": "ollama"})
    runtime = RuntimeLlmConfig(settings, UsageRecorder(),
                               transport=fake.transport)
    query = "create payment refund invoice"
    in_memory = asyncio.run(
        RetrievalService(settings, runtime).retrieve(query, indexed))
    knn = asyncio.run(
        RetrievalService(settings, runtime,
                         vector_index=KnnIndex()).retrieve(query, indexed))
    assert [item.path for item in knn] == \
        [item.path for item in in_memory]
    assert knn and knn[0].path == "/api/payments"
    store.close()
