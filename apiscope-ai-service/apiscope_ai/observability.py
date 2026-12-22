"""Correlation IDs, structured-log context and in-memory metrics.

One correlation ID per internal request: accepted from the Java app
(``X-Correlation-ID`` / ``X-Request-ID``), echoed on the response and
included in the structured request log line. IDs are validated to a
small printable alphabet so a hostile header can never inject log
lines. Request/response bodies and API keys are never logged.

Metrics are plain counters (no external registry): HTTP
requests/errors/latency buckets, provider calls/errors, catalogue and
embedding cache hits, store recoveries. Exposed read-only on the
authenticated ``GET /internal/v1/metrics`` route.
"""

from __future__ import annotations

import contextvars
import logging
import re
import threading
import uuid
from typing import Optional

_correlation_id: contextvars.ContextVar[Optional[str]] = \
    contextvars.ContextVar("apiscope_correlation_id", default=None)

_SAFE_ID = re.compile(r"^[A-Za-z0-9._-]{1,128}$")
LATENCY_BUCKETS_MS = (10, 50, 100, 500, 1000, 5000)


def sanitise_correlation_id(value: Optional[str]) -> Optional[str]:
    """The header value if it is safe to log/echo, else None."""
    if value and _SAFE_ID.match(value.strip()):
        return value.strip()
    return None


def clean_log_value(value: object, limit: int = 200) -> str:
    """A value safe for a structured log line: control characters
    (CR/LF above all) become ``?`` so a hostile path/method can
    never inject extra log lines."""
    text = "" if value is None else str(value)
    cleaned = "".join(
        ch if 0x20 <= ord(ch) != 0x7F else "?" for ch in text)
    return cleaned[:limit]


def new_correlation_id() -> str:
    return uuid.uuid4().hex


def set_correlation_id(value: Optional[str]):
    return _correlation_id.set(value)


def reset_correlation_id(token) -> None:
    _correlation_id.reset(token)


def current_correlation_id() -> Optional[str]:
    return _correlation_id.get()


class CorrelationLogFilter(logging.Filter):
    """Attach the current correlation ID to every log record."""

    def filter(self, record: logging.LogRecord) -> bool:
        record.correlation_id = current_correlation_id() or "-"
        return True


class Metrics:
    """Thread-safe counters; snapshot is a plain JSON-ready dict."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._http_requests = 0
        self._http_errors = 0
        self._http_latency_ms_total = 0.0
        self._latency_buckets = {str(b): 0 for b in LATENCY_BUCKETS_MS}
        self._latency_over = 0
        self._provider_calls = 0
        self._provider_errors = 0
        self._catalogue_cache_hits = 0
        self._catalogue_cache_misses = 0
        self._embedding_cache_hits = 0
        self._embedding_cache_misses = 0
        self._embedding_coalesced = 0
        self._store_recoveries = 0

    def record_http(self, status: int, duration_ms: float) -> None:
        with self._lock:
            self._http_requests += 1
            if status >= 400:
                self._http_errors += 1
            self._http_latency_ms_total += duration_ms
            for bucket in LATENCY_BUCKETS_MS:
                if duration_ms <= bucket:
                    self._latency_buckets[str(bucket)] += 1
                    break
            else:
                self._latency_over += 1

    def record_provider_call(self, failed: bool) -> None:
        with self._lock:
            self._provider_calls += 1
            if failed:
                self._provider_errors += 1

    def record_catalogue_cache(self, hit: bool) -> None:
        with self._lock:
            if hit:
                self._catalogue_cache_hits += 1
            else:
                self._catalogue_cache_misses += 1

    def record_embedding_cache(self, hit: bool,
                               coalesced: bool = False) -> None:
        with self._lock:
            if hit:
                self._embedding_cache_hits += 1
            else:
                self._embedding_cache_misses += 1
            if coalesced:
                self._embedding_coalesced += 1

    def record_store_recovery(self) -> None:
        with self._lock:
            self._store_recoveries += 1

    def snapshot(self) -> dict:
        with self._lock:
            requests = self._http_requests
            return {
                "http": {
                    "requests": requests,
                    "errors": self._http_errors,
                    "latencyMsTotal": round(
                        self._http_latency_ms_total, 1),
                    "latencyMsAverage": round(
                        self._http_latency_ms_total / requests, 1)
                    if requests else None,
                    "latencyBucketsMs": {
                        **self._latency_buckets,
                        "over5000": self._latency_over,
                    },
                },
                "provider": {
                    "calls": self._provider_calls,
                    "errors": self._provider_errors,
                },
                "catalogueCache": {
                    "hits": self._catalogue_cache_hits,
                    "misses": self._catalogue_cache_misses,
                },
                "embeddingCache": {
                    "hits": self._embedding_cache_hits,
                    "misses": self._embedding_cache_misses,
                    "coalesced": self._embedding_coalesced,
                },
                "storeRecoveries": self._store_recoveries,
            }
