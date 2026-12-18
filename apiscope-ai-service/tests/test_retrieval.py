"""BM25 / RRF / rerank / dedupe / min-score / expansion."""

import asyncio

from apiscope_ai.index.documents import Document, IndexedDocument
from apiscope_ai.llm.runtime_config import RuntimeLlmConfig
from apiscope_ai.llm.usage import UsageRecorder
from apiscope_ai.retrieval.keyword import KeywordScorer, tokenize
from apiscope_ai.retrieval.query import expand_query
from apiscope_ai.retrieval.service import RetrievalService, fuse_rankings
from apiscope_ai.settings import Settings
from conftest import fake_vector, make_document


def indexed(*raw_documents):
    result = []
    for raw in raw_documents:
        document = Document(id=raw["id"], text=raw["text"],
                            metadata=raw["metadata"])
        result.append(IndexedDocument(
            document=document,
            vector=tuple(fake_vector(raw["text"]))))
    return result


def service(fake, env=None):
    settings = Settings.from_env({
        "APISCOPE_LLM_PROVIDER": "ollama", **(env or {})})
    runtime = RuntimeLlmConfig(settings, UsageRecorder(),
                               transport=fake.transport)
    return RetrievalService(settings, runtime)


PAYMENT = make_document()
USER = make_document("doc-2", method="GET", path="/api/users",
                     controller="UserController", summary="List users",
                     body_type="none", body_fields="none")
ORDER = make_document("doc-3", method="POST", path="/api/orders",
                      controller="OrderController",
                      summary="Create an order")


def test_tokenize_camelcase_and_stemming():
    assert tokenize("createPayment APIs") == ["create", "payment"]
    assert tokenize("categories") == ["category"]
    assert tokenize("the api") == []


def test_bm25_ranks_exact_terms_first():
    docs = [Document(id=d["id"], text=d["text"], metadata=d["metadata"])
            for d in (USER, PAYMENT, ORDER)]
    ranked = KeywordScorer().score("create payment amount", docs)
    assert ranked[0][0].id == "doc-1"
    assert all(score > 0 for _, score in ranked)


def test_rrf_normalisation():
    fused = fuse_rankings([["a", "b"], ["a", "c"]])
    assert fused["a"] == 1.0
    assert fused["b"] == fused["c"] < fused["a"]


def test_hybrid_retrieval_sources(fake):
    result = asyncio.run(service(fake).retrieve(
        "How do I create a payment?", indexed(PAYMENT, USER, ORDER)))
    assert result
    assert result[0].source() == {"method": "POST",
                                  "path": "/api/payments",
                                  "serviceName": "local"}


def test_min_score_drops_irrelevant(fake):
    result = asyncio.run(service(fake).retrieve(
        "zebra xylophone quasar", indexed(PAYMENT, USER)))
    assert result == []


def test_dedupe_same_service_method_path(fake):
    duplicate = make_document("doc-1-copy")
    result = asyncio.run(service(fake).retrieve(
        "create payment", indexed(PAYMENT, duplicate, USER)))
    paths = [(item.method, item.path) for item in result]
    assert paths.count(("POST", "/api/payments")) == 1


def test_same_path_two_services_stays_two(fake):
    billing = make_document("doc-b", service="billing")
    result = asyncio.run(service(fake).retrieve(
        "create payment", indexed(PAYMENT, billing)))
    services = {item.service_name for item in result}
    assert services == {"local", "billing"}


def test_method_and_path_boosts(fake):
    result = asyncio.run(service(fake).retrieve(
        "DELETE /api/payments endpoint", indexed(PAYMENT, USER)))
    assert result[0].path == "/api/payments"


def test_follow_up_expansion():
    history = [
        {"role": "user", "content": "Show payment endpoints"},
        {"role": "assistant",
         "content": "Use [POST] /api/payments to create one."},
    ]
    expanded = expand_query("what about its delete endpoint?", history)
    assert "/api/payments" in expanded
    assert expand_query("plain question", []) == "plain question"


def test_vector_failure_degrades_to_keyword(fake):
    fake.embed_status = 500
    result = asyncio.run(service(fake).retrieve(
        "create payment amount currency", indexed(PAYMENT, USER)))
    assert result and result[0].path == "/api/payments"
