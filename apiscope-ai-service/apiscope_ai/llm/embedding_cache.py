"""Bounded embedding cache with request coalescing.

Repeated query/document text under the same embedding identity
(provider + model + base URL + key fingerprint — never the raw key)
returns the cached vector instead of another provider call.
Concurrent requests for the same text coalesce onto one in-flight
provider call. Failures are never cached. ``max_entries=0``
disables caching (coalescing still applies while a call is in
flight only if caching is enabled; disabled means pass-through).
"""

from __future__ import annotations

import asyncio
import hashlib
from collections import OrderedDict
from typing import Optional

from ..observability import Metrics
from ..providers.base import EmbedResult


def identity_fingerprint(provider: Optional[str], model: Optional[str],
                         base_url: Optional[str],
                         api_key: Optional[str]) -> str:
    """Stable identity for cache keys; the key itself is only hashed."""
    digest = hashlib.sha256()
    for part in (provider or "", model or "", base_url or "",
                 api_key or ""):
        digest.update(part.encode("utf-8"))
        digest.update(b"\n")
    return digest.hexdigest()[:32]


class EmbeddingCache:
    """LRU cache of vectors keyed by (identity, text hash)."""

    def __init__(self, max_entries: int = 256,
                 metrics: Optional[Metrics] = None) -> None:
        self._max_entries = max(0, max_entries)
        self._metrics = metrics
        self._entries: OrderedDict[tuple[str, str],
                                   tuple[float, ...]] = OrderedDict()
        self._inflight: dict[tuple[str, str],
                             asyncio.Task] = {}

    @property
    def enabled(self) -> bool:
        return self._max_entries > 0

    def __len__(self) -> int:
        return len(self._entries)

    async def get_or_embed(self, identity: str, text: str,
                           embed, *, force: bool = False,
                           record_tokens: bool = True) -> EmbedResult:
        """Return a cached/coalesced vector or call ``embed()`` once.

        ``force`` (reindex bypass) skips the cache read but still
        coalesces with an in-flight call and refreshes the cache
        with the fresh vector. The in-flight task's done-callback
        owns inflight cleanup and caching, so cancelling the leader
        (or any follower) neither loses the result nor leaks the
        in-flight entry.
        """
        if not self.enabled:
            return await embed()
        key = (identity,
               hashlib.sha256(text.encode("utf-8")).hexdigest())
        if not force:
            cached = self._entries.get(key)
            if cached is not None:
                self._entries.move_to_end(key)
                self._record(hit=True)
                # Tokens were reported by the original call; a hit
                # must not double-count them.
                return EmbedResult(vector=list(cached), tokens=None)
        task = self._inflight.get(key)
        if task is not None:
            self._record(hit=True, coalesced=True)
            result = await asyncio.shield(task)
            return EmbedResult(
                vector=list(result.vector), tokens=result.tokens,
                coalesced=True,
                tokens_recorded=result.tokens_recorded)
        self._record(hit=False)
        task = asyncio.ensure_future(self._run(embed, record_tokens))
        self._inflight[key] = task
        task.add_done_callback(
            lambda done, k=key: self._on_done(k, done))
        result = await asyncio.shield(task)
        return result

    @staticmethod
    async def _run(embed, record_tokens: bool) -> EmbedResult:
        result = await embed()
        return EmbedResult(vector=list(result.vector),
                           tokens=result.tokens,
                           tokens_recorded=record_tokens)

    def _on_done(self, key, task: asyncio.Task) -> None:
        if self._inflight.get(key) is task:
            del self._inflight[key]
        if task.cancelled():
            return
        error = task.exception()  # retrieved: never "never retrieved"
        if error is not None:
            return  # failures are never cached
        self._store(key, tuple(task.result().vector))

    def _store(self, key: tuple[str, str],
               vector: tuple[float, ...]) -> None:
        self._entries[key] = vector
        self._entries.move_to_end(key)
        while len(self._entries) > self._max_entries:
            self._entries.popitem(last=False)

    def _record(self, hit: bool, coalesced: bool = False) -> None:
        if self._metrics is not None:
            self._metrics.record_embedding_cache(hit, coalesced)


class CachingEmbeddingClient:
    """EmbeddingClient decorator: cache + coalesce around a delegate.

    Sits outside the usage recorder, so cache hits record no usage
    (no provider call happened — tokens honestly stay unreported).
    """

    def __init__(self, delegate, cache: EmbeddingCache,
                 identity: str) -> None:
        self._delegate = delegate
        self._cache = cache
        self._identity = identity
        self.provider = delegate.provider
        self.model = delegate.model

    async def embed(self, text: str,
                    record_tokens: bool = True,
                    bypass_cache: bool = False) -> EmbedResult:
        result = await self._cache.get_or_embed(
            self._identity, text,
            lambda: self._delegate.embed(
                text, record_tokens=record_tokens),
            force=bypass_cache, record_tokens=record_tokens)
        if result.coalesced:
            # Count the follower as a request; attribute the tokens
            # to it only when the leader did not record them and
            # this caller asked for token recording.
            record = getattr(self._delegate, "record_coalesced", None)
            if record is not None:
                record(result.tokens if record_tokens
                       and not result.tokens_recorded else None)
            return EmbedResult(vector=result.vector, tokens=None)
        return result
