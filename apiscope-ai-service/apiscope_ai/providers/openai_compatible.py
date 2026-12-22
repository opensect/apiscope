"""Shared client for OpenAI-compatible endpoints (OpenAI, Groq, Gemini).

Each provider still has its own file deciding defaults and capability;
this module only avoids triplicating the wire protocol: ``POST
{base}/chat/completions`` (JSON + SSE streaming) and ``POST
{base}/embeddings``, with a Bearer key header — never in the URL.
"""

from __future__ import annotations

import json
from typing import AsyncIterator, Optional

from ..transport import TransportError, as_http_client
from .base import (DEFAULT_MAX_OUTPUT_TOKENS, ChatResult, EmbedResult,
                   ProviderError, Side, StreamChunk, Tokens, as_int,
                   checked_base_url, render_system_prompt,
                   validate_vector)


def join_url(base_url: str, path: str) -> str:
    """Shared base+path join (catalogues and clients agree on it)."""
    return (base_url or "").rstrip("/") + "/" + path.lstrip("/")


def endpoint_url(base_url: str, resource: str) -> str:
    """Join a base URL with a resource, without doubling ``/v1``.

    Versioned bases (``.../v1``, ``.../openai``, Gemini's
    ``.../v1beta/openai``) get ``/{resource}``; a bare host base keeps
    the ``/v1/{resource}`` default — the Java ``OpenAiCompatibleModels``
    rule, so Groq/Gemini URLs never double the version segment.
    """
    base = (base_url or "").rstrip("/")
    versioned = (base.endswith("/v1") or base.endswith("/openai")
                 or "/v1beta/openai" in base)
    return join_url(base, resource) if versioned \
        else join_url(base, f"v1/{resource}")


class OpenAiCompatibleClient:
    """Chat + embedding client for one resolved side."""

    def __init__(self, side: Side, timeout_seconds: int,
                 transport=None,
                 include_stream_usage: bool = True,
                 max_output_tokens: int =
                 DEFAULT_MAX_OUTPUT_TOKENS) -> None:
        checked_base_url(side.base_url,
                         side.provider or "LLM provider",
                         side.api_key)
        self._side = side
        self.provider = side.provider or "openai-compatible"
        self.model = side.model
        self._timeout = timeout_seconds
        self._http = as_http_client(transport)
        self._include_stream_usage = include_stream_usage
        self._max_output_tokens = max(1, int(max_output_tokens))

    def _headers(self) -> dict[str, str]:
        headers = {"Accept": "application/json",
                   "Content-Type": "application/json"}
        if self._side.api_key:
            headers["Authorization"] = f"Bearer {self._side.api_key}"
        return headers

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
            "max_tokens": self._max_output_tokens,
        }
        data = await self._post_json("chat/completions", payload)
        return ChatResult(text=_chat_text(data, self.provider),
                          tokens=_usage_tokens(data.get("usage")))

    async def stream(self, system_template: str, context: str,
                     question: str) -> AsyncIterator[StreamChunk]:
        payload: dict = {
            "model": self.model,
            "messages": self._messages(system_template, context, question),
            "stream": True,
            "max_tokens": self._max_output_tokens,
        }
        if self._include_stream_usage:
            payload["stream_options"] = {"include_usage": True}
        url = endpoint_url(self._side.base_url or "", "chat/completions")
        try:
            async with self._http.stream(
                "POST", url, json=payload, headers=self._headers(),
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
        if not line.startswith("data:"):
            return None
        data = line[len("data:"):].strip()
        if not data or data == "[DONE]":
            return None
        try:
            chunk = json.loads(data)
        except (ValueError, RecursionError):
            raise ProviderError(self.provider,
                                detail="unreadable stream chunk") from None
        if not isinstance(chunk, dict):
            return None
        if chunk.get("error"):
            # In-stream error object: surface it, never swallow it
            # as an empty successful stream.
            raise ProviderError(
                self.provider,
                detail="provider returned an error object")
        usage = _usage_tokens(chunk.get("usage"))
        text = ""
        choices = chunk.get("choices")
        if isinstance(choices, list) and choices:
            first = choices[0]
            if isinstance(first, dict):
                delta = first.get("delta") or first.get("message") or {}
                content = delta.get("content") \
                    if isinstance(delta, dict) else None
                if isinstance(content, str):
                    text = content
        if text or usage is not None:
            return StreamChunk(text=text, tokens=usage)
        return None

    async def embed(self, text: str,
                    record_tokens: bool = True,
                    bypass_cache: bool = False) -> EmbedResult:
        # bypass_cache is honoured by the caching decorator above
        # this client; accepted here for protocol parity.
        payload = {"model": self.model, "input": text}
        data = await self._post_json("embeddings", payload)
        entries = data.get("data")
        if not isinstance(entries, list) or not entries:
            raise ProviderError(self.provider,
                                detail="embedding response had no data")
        first = entries[0]
        vector = first.get("embedding") if isinstance(first, dict) else None
        return EmbedResult(vector=validate_vector(vector, self.provider),
                           tokens=_usage_tokens(data.get("usage")))

    async def _post_json(self, resource: str, payload: dict) -> dict:
        url = endpoint_url(self._side.base_url or "", resource)
        try:
            response = await self._http.post(
                url, json=payload, headers=self._headers(),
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
        if not isinstance(data, dict):
            raise ProviderError(self.provider, detail="unreadable response")
        error = data.get("error")
        if error:
            raise ProviderError(self.provider,
                                detail="provider returned an error object")
        return data


def _chat_text(data: dict, provider: str) -> str:
    choices = data.get("choices")
    if not isinstance(choices, list) or not choices:
        raise ProviderError(provider, detail="chat response had no choices")
    first = choices[0]
    message = first.get("message") if isinstance(first, dict) else None
    content = message.get("content") if isinstance(message, dict) else None
    if isinstance(content, str):
        return content
    if isinstance(content, list):  # content parts
        parts = [part.get("text") for part in content
                 if isinstance(part, dict)
                 and isinstance(part.get("text"), str)]
        return "".join(parts)
    return ""


def _usage_tokens(usage: object) -> Optional[Tokens]:
    if not isinstance(usage, dict):
        return None
    tokens = Tokens(prompt=as_int(usage.get("prompt_tokens")),
                    completion=as_int(usage.get("completion_tokens")),
                    total=as_int(usage.get("total_tokens")))
    return tokens if tokens.any_reported else None

