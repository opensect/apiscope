"""Provider contracts: definitions, resolved sides and client protocol.

One file per provider (ollama/openai/groq/gemini) declares its
definition and builds its client; selection logic depends only on
these abstractions, exactly like the Java ``LlmProviderDefinition`` /
``LlmClientFactory`` split. Adding a provider means one new file plus
one registry line.
"""

from __future__ import annotations

from dataclasses import dataclass, field
import logging
import math
from typing import AsyncIterator, Optional, Protocol
from urllib.parse import urlparse

log = logging.getLogger("apiscope_ai.providers")

DEFAULT_MAX_OUTPUT_TOKENS = 4096


@dataclass(frozen=True)
class ProviderDefinition:
    """What one provider is: defaults, key env var, capabilities."""

    provider: str
    default_chat_model: str
    default_embedding_model: Optional[str]  # None = no embeddings API
    default_base_url: str
    api_key_env_var: Optional[str]  # None = no key needed
    base_url_env_var: Optional[str]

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
        """Embedding identity recorded in the vector-store marker.

        Includes the base URL: the same provider+model name served
        from a different host can produce a different vector space,
        so a base-URL change must re-embed like a model change.
        """
        provider = self.provider or "none"
        model = (self.model or "").strip() or "unknown"
        base = (self.base_url or "").strip().rstrip("/")
        return f"{provider}|{model}|{base}"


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
    # Internal attribution for request coalescing: a coalesced
    # follower knows whether the leader already recorded the tokens.
    coalesced: bool = False
    tokens_recorded: bool = False


@dataclass(frozen=True)
class StreamChunk:
    """One streamed piece: text plus any usage reported with it.

    Token attribution travels with the stream itself; there is no
    shared ``last_stream_tokens`` state for concurrent streams on
    one client to race over. A usage-only final chunk has empty text.
    """

    text: str = ""
    tokens: Optional[Tokens] = None


class ProviderError(Exception):
    """An upstream provider call failed.

    Carries only the HTTP status (if any) — never the upstream body or
    the API key, so it is always safe to log the type/status.
    """

    def __init__(self, provider: str, status: Optional[int] = None,
                 detail: str = "", kind: str = "") -> None:
        super().__init__(f"{provider} call failed"
                         + (f" (HTTP {status})" if status else ""))
        self.provider = provider
        self.status = status
        self.detail = detail
        # Transport kind (timeout/busy/...) so callers can answer a
        # plain 504/503 instead of a generic 502. Never a body/key.
        self.kind = kind


class ChatClient(Protocol):
    """Blocking-style chat completion plus token streaming."""

    provider: str
    model: Optional[str]

    async def complete(self, system_template: str, context: str,
                       question: str) -> ChatResult: ...

    def stream(self, system_template: str, context: str,
               question: str) -> AsyncIterator[StreamChunk]: ...


class EmbeddingClient(Protocol):
    provider: str
    model: Optional[str]

    async def embed(self, text: str,
                    record_tokens: bool = True,
                    bypass_cache: bool = False) -> EmbedResult: ...


def render_system_prompt(template: str, context: str) -> str:
    """Fill the ``{context}`` placeholder (Java template semantics)."""
    return template.replace("{context}", context)


MAX_REPORTED_TOKENS = 10 ** 12
MAX_EMBEDDING_DIMENSION = 16384


def as_int(value: object) -> Optional[int]:
    """Provider-reported count: clamped to a sane non-negative range."""
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return max(0, min(MAX_REPORTED_TOKENS, value))
    if isinstance(value, float) and math.isfinite(value) \
            and value.is_integer():
        return max(0, min(MAX_REPORTED_TOKENS, int(value)))
    return None


def validate_vector(value: object, provider: str) -> list[float]:
    """A usable embedding vector, or ProviderError.

    Rejects missing/non-numeric entries, NaN/Inf, the zero vector
    (cosine is undefined for it) and absurd dimensions.
    """
    if not isinstance(value, list) or not value:
        raise ProviderError(provider, detail="embedding vector missing")
    if len(value) > MAX_EMBEDDING_DIMENSION:
        raise ProviderError(provider,
                            detail="embedding vector dimension too large")
    vector: list[float] = []
    for item in value:
        if isinstance(item, bool) or not isinstance(item, (int, float)):
            raise ProviderError(provider, detail="embedding vector invalid")
        number = float(item)
        if not math.isfinite(number):
            raise ProviderError(provider, detail="embedding vector invalid")
        vector.append(number)
    if all(number == 0.0 for number in vector):
        raise ProviderError(provider, detail="embedding vector is zero")
    return vector


def base_url_problem(base_url: Optional[str],
                     provider_label: str) -> Optional[str]:
    """Plain-English problem for an unusable provider base URL.

    Only http/https with a host is accepted and embedded
    credentials (userinfo) are rejected outright — a key must ride
    in its header, never in a URL that could be logged or paired
    with another host. The URL itself is never echoed back.
    """
    value = (base_url or "").strip()
    if not value:
        return (f"The {provider_label} base URL is empty — set it to "
                "the provider's http(s) API address.")
    if any(ord(ch) < 0x20 or ord(ch) == 0x7F or ch.isspace()
           for ch in value):
        return (f"The {provider_label} base URL contains spaces or "
                "control characters — check the configured value.")
    parsed = urlparse(value)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        return (f"The {provider_label} base URL is not a valid "
                "http(s) URL — check the configured base URL.")
    if parsed.username or parsed.password:
        return (f"The {provider_label} base URL must not contain a "
                "username or password — remove the credentials from "
                "the URL; the API key is sent in its header instead.")
    try:
        _ = parsed.port
    except ValueError:
        return (f"The {provider_label} base URL has an invalid "
                "port — check the configured base URL.")
    return None


def warn_if_plain_http(base_url: Optional[str], provider_label: str,
                       api_key: Optional[str]) -> None:
    """Loud plain warning: a key over http:// travels in clear text.

    Not a refusal (a local proxy may legitimately be http), but
    never silent for key-bearing providers.
    """
    if api_key and (base_url or "").strip().lower().startswith("http://"):
        log.warning(
            "WARNING: the %s base URL uses http://, so its API key "
            "is sent without encryption. Use https:// unless this "
            "is a trusted local proxy.", provider_label)


def checked_base_url(base_url: Optional[str], provider_label: str,
                     api_key: Optional[str] = None) -> str:
    """Validate (raise ValueError plainly) + http warning; return URL."""
    problem = base_url_problem(base_url, provider_label)
    if problem:
        raise ValueError(problem)
    warn_if_plain_http(base_url, provider_label, api_key)
    return (base_url or "").strip()
