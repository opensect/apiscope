"""Provider contracts: definitions, resolved sides and client protocol.

One file per provider (ollama/openai/groq/gemini) declares its
definition and builds its client; selection logic depends only on
these abstractions, exactly like the Java ``LlmProviderDefinition`` /
``LlmClientFactory`` split. Adding a provider means one new file plus
one registry line.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import AsyncIterator, Optional, Protocol

import httpx


@dataclass(frozen=True)
class ProviderDefinition:
    """What one provider is: defaults, key env var, capabilities."""

    provider: str
    default_chat_model: str
    default_embedding_model: Optional[str]  # None = no embeddings API
    default_base_url: str
    api_key_env_var: Optional[str]  # None = no key needed
    base_url_env_var: Optional[str]
    label: str  # display name for plain-English errors, e.g. "OpenAI"

    @property
    def supports_embedding(self) -> bool:
        return self.default_embedding_model is not None

    @property
    def api_key_required(self) -> bool:
        return self.api_key_env_var is not None


@dataclass(frozen=True)
class Side:
    """One resolved chat/embedding side. ``api_key`` is construction-only."""

    provider: Optional[str]  # None = nothing selected
    model: Optional[str]
    base_url: Optional[str]
    api_key: Optional[str] = field(default=None, repr=False)
    api_key_required: bool = False
    api_key_env_var: Optional[str] = None
    problem: Optional[str] = None

    @property
    def api_key_configured(self) -> bool:
        return self.api_key is not None

    @property
    def usable(self) -> bool:
        return self.provider is not None and self.problem is None

    def identity(self) -> str:
        """Embedding identity recorded in the vector-store marker."""
        provider = self.provider or "none"
        model = (self.model or "").strip() or "unknown"
        return f"{provider}|{model}"


@dataclass(frozen=True)
class Tokens:
    """Provider-reported token counts; any field may be unreported."""

    prompt: Optional[int] = None
    completion: Optional[int] = None
    total: Optional[int] = None

    @property
    def any_reported(self) -> bool:
        return (self.prompt is not None or self.completion is not None
                or self.total is not None)


@dataclass(frozen=True)
class ChatResult:
    text: str
    tokens: Optional[Tokens] = None


@dataclass(frozen=True)
class EmbedResult:
    vector: list[float]
    tokens: Optional[Tokens] = None


class ProviderError(Exception):
    """An upstream provider call failed.

    Carries only the HTTP status (if any) — never the upstream body or
    the API key, so it is always safe to log the type/status.
    """

    def __init__(self, provider: str, status: Optional[int] = None,
                 detail: str = "") -> None:
        super().__init__(f"{provider} call failed"
                         + (f" (HTTP {status})" if status else ""))
        self.provider = provider
        self.status = status
        self.detail = detail


class ChatClient(Protocol):
    """Blocking-style chat completion plus token streaming."""

    provider: str
    model: Optional[str]

    async def complete(self, system_template: str, context: str,
                       question: str) -> ChatResult: ...

    def stream(self, system_template: str, context: str,
               question: str) -> AsyncIterator[str]: ...

    @property
    def last_stream_tokens(self) -> Optional[Tokens]: ...


class EmbeddingClient(Protocol):
    provider: str
    model: Optional[str]

    async def embed(self, text: str,
                    record_tokens: bool = True) -> EmbedResult: ...


def render_system_prompt(template: str, context: str) -> str:
    """Fill the ``{context}`` placeholder (Java template semantics)."""
    return template.replace("{context}", context)


def http_timeout(timeout_seconds: int) -> httpx.Timeout:
    """Read timeout with a capped connect timeout, as in Java."""
    return httpx.Timeout(
        connect=min(10.0, float(timeout_seconds)),
        read=float(timeout_seconds),
        write=float(timeout_seconds),
        pool=float(timeout_seconds),
    )


def make_http_client(transport: Optional[httpx.AsyncBaseTransport],
                     timeout_seconds: int) -> httpx.AsyncClient:
    """One client per call keeps timeouts exact and transports stub-able.

    ``trust_env=False``: requests carrying API keys must go direct to
    the configured provider endpoint, never through an ambient proxy.
    """
    return httpx.AsyncClient(
        transport=transport,
        timeout=http_timeout(timeout_seconds),
        trust_env=False,
        follow_redirects=False,
    )


def as_int(value: object) -> Optional[int]:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None
