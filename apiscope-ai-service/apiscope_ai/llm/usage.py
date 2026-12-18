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

import threading
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import AsyncIterator, Optional

from ..providers.base import ChatResult, EmbedResult, Tokens


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


@dataclass
class _Counters:
    requests: int = 0
    successes: int = 0
    errors: int = 0
    token_reports: int = 0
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
                entry.prompt_tokens += tokens.prompt or 0
                entry.completion_tokens += tokens.completion or 0
                entry.total_tokens += tokens.total or 0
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
        if len(self._counters) >= self._max_entries:
            key = ("other", "other", key[2])
        return self._counters.setdefault(key, _Counters())

    @staticmethod
    def _to_entry(key: tuple[str, str, str], counters: _Counters) -> dict:
        reported = counters.token_reports > 0
        return {
            "provider": key[0],
            "model": key[1],
            "capability": key[2],
            "requests": counters.requests,
            "successes": counters.successes,
            "errors": counters.errors,
            "tokenReports": counters.token_reports,
            "promptTokens": counters.prompt_tokens if reported else None,
            "completionTokens": (counters.completion_tokens
                                 if reported else None),
            "totalTokens": counters.total_tokens if reported else None,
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

    @property
    def last_stream_tokens(self) -> Optional[Tokens]:
        return self._delegate.last_stream_tokens

    async def complete(self, system_template: str, context: str,
                       question: str) -> ChatResult:
        try:
            result = await self._delegate.complete(
                system_template, context, question)
        except Exception:
            self._recorder.record_error(self.provider, self.model, "chat")
            raise
        self._recorder.record_success(self.provider, self.model, "chat",
                                      result.tokens)
        return result

    async def stream(self, system_template: str, context: str,
                     question: str) -> AsyncIterator[str]:
        try:
            async for token in self._delegate.stream(
                    system_template, context, question):
                yield token
        except GeneratorExit:
            raise  # client went away: record nothing
        except Exception:
            self._recorder.record_error(self.provider, self.model, "chat")
            raise
        self._recorder.record_success(
            self.provider, self.model, "chat",
            self._delegate.last_stream_tokens)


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
                    record_tokens: bool = True) -> EmbedResult:
        try:
            result = await self._delegate.embed(text)
        except Exception:
            self._recorder.record_error(
                self.provider, self.model, "embedding")
            raise
        self._recorder.record_success(
            self.provider, self.model, "embedding",
            result.tokens if record_tokens else None)
        return result
