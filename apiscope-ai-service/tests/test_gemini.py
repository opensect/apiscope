"""Gemini provider: dedicated module over Google's REST endpoints.

Chat/streaming/embeddings use the OpenAI-compatible ``v1beta/openai``
base with a Bearer key; model listing uses native ``v1beta/models``
with ``x-goog-api-key`` (covered in test_catalogs). No google-genai
SDK: native REST via httpx covers everything and stays lighter.
"""

import asyncio
import json

from apiscope_ai.providers import gemini
from apiscope_ai.providers.base import Side
from conftest import make_document, sync_documents, wait_for_state


def gemini_side(model="gemini-4-hydrogen"):
    return Side(provider="gemini", model=model,
                base_url=gemini.DEFINITION.default_base_url,
                api_key="gemini-secret",
                api_key_required=True,
                api_key_env_var="GEMINI_API_KEY")


def test_gemini_definition_defaults():
    definition = gemini.DEFINITION
    assert definition.provider == "gemini"
    assert definition.default_chat_model == "gemini-4-hydrogen"
    assert definition.default_embedding_model == "gemini-embedding-001"
    assert definition.supports_embedding is True
    assert definition.api_key_required is True
    assert definition.api_key_env_var == "GEMINI_API_KEY"


def test_gemini_chat_wire_and_usage(fake):
    client = gemini.create_client(gemini_side(), 30, fake.transport)
    result = asyncio.run(client.complete("Prompt {context}", "CTX", "How?"))
    assert "Assumption:" in result.text
    assert result.tokens.prompt == 11
    assert result.tokens.completion == 5
    assert result.tokens.total == 16
    request = fake.requests[-1]
    assert str(request.url) == (
        "https://generativelanguage.googleapis.com"
        "/v1beta/openai/chat/completions")
    assert request.headers["Authorization"] == "Bearer gemini-secret"
    assert "gemini-secret" not in str(request.url)
    payload = json.loads(request.content)
    assert payload["model"] == "gemini-4-hydrogen"
    assert payload["stream"] is False


def test_gemini_streaming_without_stream_options(fake):
    client = gemini.create_client(gemini_side(), 30, fake.transport)

    async def collect():
        return [chunk async for chunk in client.stream("S {context}",
                                                       "C", "Q")]

    chunks = asyncio.run(collect())
    assert [c.text for c in chunks if c.text] == fake.stream_tokens
    # Usage travels with the final chunk when reported.
    assert [c.tokens.total for c in chunks if c.tokens] == [16]
    payload = json.loads(fake.requests[-1].content)
    assert payload["stream"] is True
    # Gemini's OpenAI-compatible streaming does not document
    # stream_options.include_usage; it must not be sent.
    assert "stream_options" not in payload


def test_gemini_embeddings_wire_and_usage(fake):
    client = gemini.create_client(
        gemini_side(model="gemini-embedding-001"), 30, fake.transport)
    result = asyncio.run(client.embed("payment payment"))
    assert len(result.vector) == 8
    assert result.tokens.prompt == 7
    request = fake.requests[-1]
    assert str(request.url).endswith("/v1beta/openai/embeddings")
    assert request.headers["Authorization"] == "Bearer gemini-secret"
    assert json.loads(request.content)["model"] == "gemini-embedding-001"


def test_gemini_selectable_in_settings_and_usage_counts(make_client, fake):
    """Both sides apply via the config API; chat + usage then report
    Gemini, and the entered key is never echoed."""
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")

    config = client.get("/internal/v1/config").json()
    gemini_option = next(p for p in config["providers"]
                         if p["provider"] == "gemini")
    assert gemini_option["supportsEmbedding"] is True
    assert gemini_option["apiKeyRequired"] is True
    assert gemini_option["apiKeyEnvVar"] == "GEMINI_API_KEY"
    assert gemini_option["defaultChatModel"] == "gemini-4-hydrogen"
    assert gemini_option["defaultEmbeddingModel"] == \
        "gemini-embedding-001"
    assert gemini_option["clientAvailable"] is True

    applied = client.post("/internal/v1/config/chat", json={
        "provider": "gemini", "apiKey": "gemini-secret"})
    assert applied.status_code == 200
    assert applied.json()["side"]["provider"] == "gemini"
    assert applied.json()["side"]["model"] == "gemini-4-hydrogen"
    assert applied.json()["side"]["source"] == "runtime"
    assert "gemini-secret" not in applied.text

    chat = client.post("/internal/v1/chat", json={
        "question": "How do I create a payment?"})
    assert chat.status_code == 200
    usage = client.get("/internal/v1/usage").json()
    gemini_chat = [e for e in usage["entries"]
                   if e["provider"] == "gemini"
                   and e["capability"] == "chat"]
    assert len(gemini_chat) == 1
    assert gemini_chat[0]["model"] == "gemini-4-hydrogen"
    assert gemini_chat[0]["requests"] == 1
    assert gemini_chat[0]["promptTokens"] == 11
    assert "gemini-secret" not in client.get("/internal/v1/usage").text

    # Embedding side too: applying Gemini embeddings reindexes with it.
    embeds_before = fake.count("/embeddings")
    applied_embedding = client.post("/internal/v1/config/embedding", json={
        "provider": "gemini", "apiKey": "gemini-secret"})
    assert applied_embedding.status_code == 200
    assert applied_embedding.json()["reindexTriggered"] is True
    assert applied_embedding.json()["side"]["model"] == \
        "gemini-embedding-001"
    status = wait_for_state(client, "ready")
    assert status["embedding"]["provider"] == "gemini"
    assert status["embedding"]["configured"] is True
    assert fake.count("/embeddings") > embeds_before
    assert "gemini-secret" not in client.get("/internal/v1/config").text
