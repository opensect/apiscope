"""In-memory LLM usage counters, per provider + model + capability.

Port of Java ``LlmUsageRecorder``: request/success/error counts and
token totals only where the provider reported them (``tokenReports``
says how many calls reported tokens, so the UI can mark tokens
unavailable instead of inventing numbers). Counters only — no
prompts, responses or keys. Bounded: once ``max_entries`` combinations
are tracked, new ones fold into a single ``other`` entry per
capability. Everything resets on restart or via the reset endpoint.
"""

from __future__ import annotations

import asyncio
import threading
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Optional

from ..providers.base import (MAX_REPORTED_TOKENS, ChatResult,
                              EmbedResult, Tokens)


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


@dataclass
class _Counters:
    requests: int = 0
    successes: int = 0
    errors: int = 0
    token_reports: int = 0
    prompt_reports: int = 0
    completion_reports: int = 0
    total_reports: int = 0
    prompt_tokens: int = 0
    completion_tokens: int = 0
    total_tokens: int = 0
    last_used_at: Optional[str] = None


class UsageRecorder:
    def __init__(self, max_entries: int = 100) -> None:
        self._max_entries = max(1, max_entries)
        self._lock = threading.Lock()
        self._counters: dict[tuple[str, str, str], _Counters] = {}
        self._since = _now_iso()

    def record_success(self, provider: Optional[str], model: Optional[str],
                       capability: str,
                       tokens: Optional[Tokens] = None) -> None:
        with self._lock:
            entry = self._entry(provider, model, capability)
            entry.requests += 1
            entry.successes += 1
            if tokens is not None and tokens.any_reported:
                entry.token_reports += 1
                # Per-field honesty: a field is only totalled (and
                # only shown) when the provider reported that field;
                # values are clamped so a bogus negative/huge count
                # cannot corrupt the totals.
                for field_name, report_name, value in (
                        ("prompt_tokens", "prompt_reports",
                         tokens.prompt),
                        ("completion_tokens", "completion_reports",
                         tokens.completion),
                        ("total_tokens", "total_reports", tokens.total)):
                    if value is not None:
                        setattr(entry, report_name,
                                getattr(entry, report_name) + 1)
                        setattr(entry, field_name,
                                getattr(entry, field_name)
                                + max(0, min(MAX_REPORTED_TOKENS,
                                             int(value))))
            entry.last_used_at = _now_iso()

    def record_error(self, provider: Optional[str], model: Optional[str],
                     capability: str) -> None:
        with self._lock:
            entry = self._entry(provider, model, capability)
            entry.requests += 1
            entry.errors += 1
            entry.last_used_at = _now_iso()

    def snapshot(self) -> dict:
        with self._lock:
            entries = [self._to_entry(key, counters)
                       for key, counters in self._counters.items()]
            since = self._since
        entries.sort(key=lambda e: (-e["requests"], e["provider"],
                                    e["model"], e["capability"]))
        return {"since": since, "entries": entries}

    def reset(self) -> None:
        with self._lock:
            self._counters.clear()
            self._since = _now_iso()

    def _entry(self, provider: Optional[str], model: Optional[str],
               capability: str) -> _Counters:
        key = (_label(provider), _label(model), _label(capability))
        existing = self._counters.get(key)
        if existing is not None:
            return existing
        # Reserve slots for the per-capability "other" overflow
        # entries so the total never exceeds max_entries (for
        # max_entries >= 3; tiny caps stay bounded by the two
        # capability buckets).
        distinct_limit = self._max_entries - 2 \
            if self._max_entries >= 3 else self._max_entries - 1
        distinct = sum(1 for k in self._counters if k[0] != "other")
        if distinct >= max(0, distinct_limit):
            key = ("other", "other", key[2])
        return self._counters.setdefault(key, _Counters())

    @staticmethod
    def _to_entry(key: tuple[str, str, str], counters: _Counters) -> dict:
        return {
            "provider": key[0],
            "model": key[1],
            "capability": key[2],
            "requests": counters.requests,
            "successes": counters.successes,
            "errors": counters.errors,
            "tokenReports": counters.token_reports,
            "promptTokens": (counters.prompt_tokens
                             if counters.prompt_reports else None),
            "completionTokens": (counters.completion_tokens
                                 if counters.completion_reports
                                 else None),
            "totalTokens": (counters.total_tokens
                            if counters.total_reports else None),
            "lastUsedAt": counters.last_used_at,
        }


def _label(value: Optional[str]) -> str:
    return value.strip() if value and value.strip() else "unknown"


class UsageRecordingChatClient:
    """Wraps a chat client, counting usage like Java ``LlmAdapter``.

    Streaming counts once when the stream completes (with the final
    chunk's usage where reported) or as an error when it fails.
    Cancellation records nothing: the provider may or may not have
    billed it.
    """

    def __init__(self, delegate, recorder: UsageRecorder) -> None:
        self._delegate = delegate
        self._recorder = recorder
        self.provider = delegate.provider
        self.model = delegate.model

    async def complete(self, system_template: str, context: str,
                       question: str) -> ChatResult:
        try:
            result = await self._delegate.complete(
                system_template, context, question)
        except asyncio.CancelledError:
            raise  # cancellation is not a provider error
        except Exception:
            self._recorder.record_error(self.provider, self.model, "chat")
            raise
        self._recorder.record_success(self.provider, self.model, "chat",
                                      result.tokens)
        return result

    async def stream(self, system_template: str, context: str,
                     question: str):
        """Yield stream chunks; usage comes from the chunks
        themselves (last reported wins), never shared state."""
        tokens: Optional[Tokens] = None
        delegate_stream = self._delegate.stream(
            system_template, context, question)
        try:
            async for chunk in delegate_stream:
                if getattr(chunk, "tokens", None) is not None:
                    tokens = chunk.tokens
                yield chunk
        except GeneratorExit:
            raise  # client went away: record nothing
        except asyncio.CancelledError:
            raise  # cancellation is not a provider error
        except Exception:
            self._recorder.record_error(self.provider, self.model, "chat")
            raise
        finally:
            aclose = getattr(delegate_stream, "aclose", None)
            if aclose is not None:
                await aclose()
        self._recorder.record_success(
            self.provider, self.model, "chat", tokens)

class UsageRecordingEmbeddingClient:
    """Wraps an embedding client, counting usage per embed call.

    Document embeds during indexing pass ``record_tokens=False``
    (Java's ``embed(Document)`` path returns only the vector, so
    tokens are honestly unavailable); query embeds record tokens
    where the provider reports them.
    """

    def __init__(self, delegate, recorder: UsageRecorder) -> None:
        self._delegate = delegate
        self._recorder = recorder
        self.provider = delegate.provider
        self.model = delegate.model

    async def embed(self, text: str,
                    record_tokens: bool = True,
                    bypass_cache: bool = False) -> EmbedResult:
        try:
            result = await self._delegate.embed(
                text, bypass_cache=bypass_cache)
        except asyncio.CancelledError:
            raise  # cancellation is not a provider error
        except Exception:
            self._recorder.record_error(
                self.provider, self.model, "embedding")
            raise
        self._recorder.record_success(
            self.provider, self.model, "embedding",
            result.tokens if record_tokens else None)
        return result


    def record_coalesced(self, tokens: Optional[Tokens]) -> None:
        """Count a coalesced follower as a request; tokens are only
        passed when the leader did not already record them."""
        self._recorder.record_success(
            self.provider, self.model, "embedding", tokens)
