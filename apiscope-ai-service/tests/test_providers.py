"""Provider wire protocol: chat/embed/stream/error mapping."""

import asyncio
import json

import httpx
import pytest

from apiscope_ai.providers.base import ProviderError, Side
from apiscope_ai.providers.groq import create_client as groq_client
from apiscope_ai.providers.ollama import OllamaClient
from apiscope_ai.providers.openai import create_client as openai_client
from apiscope_ai.providers.openai_compatible import endpoint_url


def side(provider="openai", model="gpt-4o-mini",
         base_url="https://api.openai.com/v1", api_key="sk-test"):
    return Side(provider=provider, model=model, base_url=base_url,
                api_key=api_key, api_key_required=True)


def test_endpoint_url_versioning():
    assert endpoint_url("https://api.openai.com/v1", "embeddings") == \
        "https://api.openai.com/v1/embeddings"
    assert endpoint_url("https://api.openai.com", "embeddings") == \
        "https://api.openai.com/v1/embeddings"
    assert endpoint_url("https://api.groq.com/openai/v1",
                        "chat/completions") == \
        "https://api.groq.com/openai/v1/chat/completions"
    assert endpoint_url(
        "https://generativelanguage.googleapis.com/v1beta/openai/",
        "chat/completions") == \
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"


def test_openai_chat_sends_bearer_and_context(fake):
    client = openai_client(side(), 30, fake.transport)
    result = asyncio.run(client.complete(
        "Prompt {context} end", "CTX", "How?"))
    assert "Assumption:" in result.text
    assert result.tokens.prompt == 11
    assert result.tokens.total == 16
    request = fake.requests[-1]
    assert request.headers["Authorization"] == "Bearer sk-test"
    assert "sk-test" not in str(request.url)
    payload = json.loads(request.content)
    assert payload["messages"][0]["content"] == "Prompt CTX end"
    assert payload["messages"][1] == {"role": "user", "content": "How?"}


def test_openai_embed_and_usage(fake):
    client = openai_client(side(), 30, fake.transport)
    result = asyncio.run(client.embed("payment payment"))
    assert len(result.vector) == 8
    assert result.tokens.prompt == 7


def test_openai_stream_tokens_and_usage(fake):
    client = openai_client(side(), 30, fake.transport)

    async def collect():
        return [chunk async for chunk in client.stream("S {context}",
                                                       "C", "Q")]

    chunks = asyncio.run(collect())
    assert [c.text for c in chunks if c.text] == fake.stream_tokens
    assert [c.tokens.total for c in chunks if c.tokens] == [16]
    payload = json.loads(fake.requests[-1].content)
    assert payload["stream_options"] == {"include_usage": True}


def test_openai_error_maps_without_body(fake):
    fake.chat_status = 401
    client = openai_client(side(), 30, fake.transport)
    with pytest.raises(ProviderError) as raised:
        asyncio.run(client.complete("S", "C", "Q"))
    assert raised.value.status == 401
    assert "bad key" not in str(raised.value)
    assert "sk-test" not in str(raised.value)


def test_openai_network_error_maps(fake):
    def boom(request):
        raise httpx.ConnectError("refused", request=request)

    client = openai_client(side(), 30, httpx.MockTransport(boom))
    with pytest.raises(ProviderError) as raised:
        asyncio.run(client.embed("x"))
    assert raised.value.status is None


def test_ollama_chat_embed_stream(fake):
    client = OllamaClient(
        side(provider="ollama", model="llama3.2",
             base_url="http://localhost:11434", api_key=None),
        30, fake.transport)
    result = asyncio.run(client.complete("S {context}", "C", "Q"))
    assert result.tokens.prompt == 11
    assert result.tokens.total == 16

    async def collect():
        return [chunk async for chunk in client.stream("S", "C", "Q")]

    chunks = asyncio.run(collect())
    assert [c.text for c in chunks if c.text] == fake.stream_tokens
    assert [c.tokens.completion for c in chunks if c.tokens] == [5]
    embedded = asyncio.run(client.embed("payment"))
    assert len(embedded.vector) == 8
    assert embedded.tokens is None  # Ollama reports no embed tokens
    assert all("Authorization" not in request.headers
               for request in fake.requests)


def test_groq_has_no_embeddings(fake):
    client = groq_client(
        side(provider="groq", model="llama-3.3-70b-versatile",
             base_url="https://api.groq.com/openai/v1"),
        30, fake.transport)
    with pytest.raises(ProviderError):
        asyncio.run(client.embed("x"))
    result = asyncio.run(client.complete("S", "C", "Q"))
    assert result.text
