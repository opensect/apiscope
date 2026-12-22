"""Ollama provider (local, no API key).

Defaults mirror Java: chat ``llama3.2``, embedding
``nomic-embed-text``, base ``http://localhost:11434`` (override via
``OLLAMA_BASE_URL`` / ``APISCOPE_LLM_BASE_URL``). Models are never
pulled automatically — pull them yourself with ``ollama pull <model>``.
Wire protocol: ``POST /api/chat`` (JSON, NDJSON when streaming) and
``POST /api/embed``.
"""

from __future__ import annotations

import json
from typing import AsyncIterator, Optional

from ..transport import TransportError, as_http_client
from .base import (DEFAULT_MAX_OUTPUT_TOKENS, ChatResult, EmbedResult,
                   ProviderDefinition, ProviderError, Side,
                   StreamChunk, Tokens, as_int, checked_base_url,
                   render_system_prompt, validate_vector)
from .openai_compatible import join_url

DEFINITION = ProviderDefinition(
    provider="ollama",
    default_chat_model="llama3.2",
    default_embedding_model="nomic-embed-text",
    default_base_url="http://localhost:11434",
    api_key_env_var=None,
    base_url_env_var="OLLAMA_BASE_URL",
)


class OllamaClient:
    """Chat + embedding client for one resolved Ollama side."""

    def __init__(self, side: Side, timeout_seconds: int,
                 transport=None,
                 max_output_tokens: int =
                 DEFAULT_MAX_OUTPUT_TOKENS) -> None:
        # ``transport`` is the shared HttpPort in production, or a raw
        # httpx transport in tests (wrapped by as_http_client).
        checked_base_url(side.base_url, "Ollama", side.api_key)
        self._max_output_tokens = max(1, int(max_output_tokens))
        self._side = side
        self.provider = "ollama"
        self.model = side.model
        self._timeout = timeout_seconds
        self._http = as_http_client(transport)

    def _url(self, path: str) -> str:
        return join_url(self._side.base_url or "", path)

    def _messages(self, system_template: str, context: str,
                  question: str) -> list[dict[str, str]]:
        return [
            {"role": "system",
             "content": render_system_prompt(system_template, context)},
            {"role": "user", "content": question},
        ]

    async def complete(self, system_template: str, context: str,
                       question: str) -> ChatResult:
        payload = {
            "model": self.model,
            "messages": self._messages(system_template, context, question),
            "stream": False,
            "options": {"num_predict": self._max_output_tokens},
        }
        data = await self._post_json("/api/chat", payload)
        return ChatResult(text=_message_text(data),
                          tokens=_ollama_tokens(data))

    async def stream(self, system_template: str, context: str,
                     question: str) -> AsyncIterator[StreamChunk]:
        payload = {
            "model": self.model,
            "messages": self._messages(system_template, context, question),
            "stream": True,
            "options": {"num_predict": self._max_output_tokens},
        }
        try:
            async with self._http.stream(
                "POST", self._url("/api/chat"), json=payload,
                headers={"Accept": "application/json",
                         "Content-Type": "application/json"},
                timeout_seconds=self._timeout,
                label=self.provider) as resp:
                if resp.status_code != 200:
                    await resp.aread()
                    raise ProviderError(self.provider, resp.status_code)
                async for line in resp.aiter_lines():
                    chunk = self._stream_line(line)
                    if chunk is not None:
                        yield chunk
        except TransportError as error:
            raise ProviderError(self.provider,
                                kind=error.kind) from None

    def _stream_line(self, line: str) -> Optional[StreamChunk]:
        line = line.strip()
        if not line:
            return None
        try:
            chunk = json.loads(line)
        except (ValueError, RecursionError):
            raise ProviderError(self.provider,
                                detail="unreadable stream chunk") from None
        if not isinstance(chunk, dict):
            return None
        if chunk.get("error"):
            raise ProviderError(self.provider,
                                detail="provider returned an error object")
        tokens = _ollama_tokens(chunk)
        text = _message_text(chunk)
        if text or tokens is not None:
            return StreamChunk(text=text, tokens=tokens)
        return None

    async def embed(self, text: str,
                    record_tokens: bool = True,
                    bypass_cache: bool = False) -> EmbedResult:
        # bypass_cache: protocol parity (caching decorator honours it).
        payload = {"model": self.model, "input": text}
        data = await self._post_json("/api/embed", payload)
        embeddings = data.get("embeddings")
        if not isinstance(embeddings, list) or not embeddings:
            raise ProviderError(self.provider,
                                detail="embedding response had no data")
        # Ollama reports no token usage for embeddings.
        return EmbedResult(
            vector=validate_vector(embeddings[0], self.provider),
                           tokens=None)

    async def _post_json(self, path: str, payload: dict) -> dict:
        try:
            response = await self._http.post(
                self._url(path), json=payload,
                headers={"Accept": "application/json",
                         "Content-Type": "application/json"},
                timeout_seconds=self._timeout, label=self.provider)
        except TransportError as error:
            raise ProviderError(self.provider,
                                kind=error.kind) from None
        if response.status_code != 200:
            raise ProviderError(self.provider, response.status_code)
        try:
            data = response.json()
        except (ValueError, RecursionError):
            raise ProviderError(self.provider,
                                detail="unreadable response") from None
        if not isinstance(data, dict) or data.get("error"):
            raise ProviderError(self.provider,
                                detail="provider returned an error object")
        return data


def _message_text(data: dict) -> str:
    message = data.get("message")
    content = message.get("content") if isinstance(message, dict) else None
    return content if isinstance(content, str) else ""


def _ollama_tokens(data: dict) -> Optional[Tokens]:
    prompt = as_int(data.get("prompt_eval_count"))
    completion = as_int(data.get("eval_count"))
    if prompt is None and completion is None:
        return None
    total = (prompt or 0) + (completion or 0)
    return Tokens(prompt=prompt, completion=completion, total=total)
