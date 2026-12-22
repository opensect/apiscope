"""TTL cache + single-flight for provider model catalogues.

Keyed by (provider, base URL, key fingerprint) — the fingerprint is
a hash, never the key. Entered keys are never cached by the caller
(one upstream call only, as before); this cache serves configured
keys and keyless providers. Bounded LRU; ``ttl_seconds=0`` disables.
"""

from __future__ import annotations

import asyncio
import hashlib
import time
from collections import OrderedDict
from typing import Optional

from ..observability import Metrics

MAX_ENTRIES = 32


def key_fingerprint(api_key: Optional[str]) -> str:
    if not api_key:
        return "none"
    return hashlib.sha256(api_key.encode("utf-8")).hexdigest()[:32]


class CatalogueCache:
    def __init__(self, ttl_seconds: int = 60,
                 metrics: Optional[Metrics] = None) -> None:
        self._ttl = max(0, ttl_seconds)
        self._metrics = metrics
        self._entries: OrderedDict[tuple, tuple[float, list]] = \
            OrderedDict()
        self._inflight: dict[tuple, asyncio.Task] = {}

    @property
    def enabled(self) -> bool:
        return self._ttl > 0

    async def get_or_fetch(self, key: tuple, fetch) -> list:
        if not self.enabled:
            return await fetch()
        now = time.monotonic()
        entry = self._entries.get(key)
        if entry is not None and entry[0] > now:
            self._entries.move_to_end(key)
            self._record(hit=True)
            return [dict(model) for model in entry[1]]
        task = self._inflight.get(key)
        if task is not None:
            self._record(hit=True)
            models = await asyncio.shield(task)
            return [dict(model) for model in models]
        self._record(hit=False)
        task = asyncio.ensure_future(fetch())
        self._inflight[key] = task
        # The done-callback owns inflight cleanup + caching, so
        # cancelling the leader neither loses a successful fetch
        # nor leaks the in-flight entry.
        task.add_done_callback(
            lambda done, k=key: self._on_done(k, done))
        models = await asyncio.shield(task)
        return [dict(model) for model in models]

    def _on_done(self, key, task: asyncio.Task) -> None:
        if self._inflight.get(key) is task:
            del self._inflight[key]
        if task.cancelled():
            return
        if task.exception() is not None:
            return  # failures are never cached
        self._entries[key] = (
            time.monotonic() + self._ttl,
            [dict(model) for model in task.result()])
        self._entries.move_to_end(key)
        while len(self._entries) > MAX_ENTRIES:
            self._entries.popitem(last=False)

    def _record(self, hit: bool) -> None:
        if self._metrics is not None:
            self._metrics.record_catalogue_cache(hit)
