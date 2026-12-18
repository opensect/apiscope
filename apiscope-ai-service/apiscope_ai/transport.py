"""Shared provider HTTP transport (one connection pool per process).

Every provider/catalogue call goes through one ``SharedHttpClient``:
a single lazily-created ``httpx.AsyncClient`` (connection pooling,
keep-alive), a semaphore bounding concurrent provider calls, and
metrics. ``httpx`` itself is imported on first use, so process start
and ``/health`` never pay for it.

Tests inject an ``httpx.MockTransport`` (or any
``AsyncBaseTransport``); it is wrapped in the same shared client, so
the stubbed path exercises the real pooling/semaphore code.

``trust_env=False``: requests carrying API keys go direct to the
configured provider endpoint, never through an ambient proxy.
Redirects are not followed (a redirect could leak the key header to
another host; providers answer directly).
"""

from __future__ import annotations

import asyncio
import logging
from contextlib import asynccontextmanager
from typing import AsyncIterator, Optional, Protocol

from .observability import Metrics, current_correlation_id

log = logging.getLogger("apiscope_ai.transport")


class TransportError(Exception):
    """A provider HTTP call failed at the transport level.

    ``kind`` is ``timeout`` or ``unreachable``; the message never
    contains the URL, headers or body (keys ride in headers).
    """

    def __init__(self, kind: str) -> None:
        super().__init__(f"provider transport {kind}")
        self.kind = kind


class HttpPort(Protocol):
    """What provider/catalogue clients depend on (not httpx itself)."""

    async def post(self, url: str, *, json: dict, headers: dict,
                   timeout_seconds: float, label: str): ...

    def stream(self, method: str, url: str, *, json: Optional[dict],
               headers: dict, timeout_seconds: float,
               label: str): ...

    async def aclose(self) -> None: ...


def http_timeout(timeout_seconds: float):
    """Read timeout with a capped connect timeout, as in Java."""
    import httpx

    return httpx.Timeout(
        connect=min(10.0, float(timeout_seconds)),
        read=float(timeout_seconds),
        write=float(timeout_seconds),
        pool=float(timeout_seconds),
    )


class SharedHttpClient:
    """One pooled httpx client + provider concurrency semaphore."""

    def __init__(self, transport=None, max_concurrency: int = 8,
                 max_connections: int = 20,
                 metrics: Optional[Metrics] = None) -> None:
        self._transport = transport
        self._max_connections = max(1, max_connections)
        self._metrics = metrics
        self._semaphore = asyncio.Semaphore(max(1, max_concurrency))
        self._client = None
        self._closed = False

    def _get_client(self):
        if self._client is None:
            import httpx

            self._client = httpx.AsyncClient(
                transport=self._transport,
                limits=httpx.Limits(
                    max_connections=self._max_connections,
                    max_keepalive_connections=min(
                        10, self._max_connections)),
                trust_env=False,
                follow_redirects=False,
            )
            self._closed = False
        return self._client

    async def post(self, url: str, *, json: dict, headers: dict,
                   timeout_seconds: float, label: str):
        """POST JSON; returns the httpx response (body already read)."""
        import httpx

        async with self._semaphore:
            try:
                response = await self._get_client().post(
                    url, json=json, headers=headers,
                    timeout=http_timeout(timeout_seconds))
            except httpx.TimeoutException:
                self._record(label, failed=True)
                raise TransportError("timeout") from None
            except httpx.HTTPError:
                self._record(label, failed=True)
                raise TransportError("unreachable") from None
            self._record(label, failed=response.status_code >= 400)
            return response

    @asynccontextmanager
    async def stream(self, method: str, url: str, *,
                     json: Optional[dict] = None,
                     headers: Optional[dict] = None,
                     timeout_seconds: float,
                     label: str) -> AsyncIterator:
        """Stream a request; the semaphore is held for the stream."""
        import httpx

        recorded = False
        async with self._semaphore:
            try:
                async with self._get_client().stream(
                        method, url, json=json, headers=headers or {},
                        timeout=http_timeout(timeout_seconds)) as resp:
                    recorded = True
                    self._record(label,
                                 failed=resp.status_code >= 400)
                    yield resp
            except httpx.TimeoutException:
                if not recorded:
                    self._record(label, failed=True)
                raise TransportError("timeout") from None
            except httpx.HTTPError:
                if not recorded:
                    self._record(label, failed=True)
                raise TransportError("unreachable") from None

    def _record(self, label: str, failed: bool) -> None:
        if self._metrics is not None:
            self._metrics.record_provider_call(failed)
        log.debug("provider call label=%s failed=%s correlation_id=%s",
                  label, failed, current_correlation_id() or "-")

    async def aclose(self) -> None:
        if self._client is not None and not self._closed:
            self._closed = True
            client, self._client = self._client, None
            await client.aclose()


def as_http_client(value, max_concurrency: int = 8,
                   max_connections: int = 20,
                   metrics: Optional[Metrics] = None
                   ) -> SharedHttpClient:
    """Accept a shared client, a raw httpx transport, or None.

    This is the injection seam: production wiring passes the one
    shared client; tests pass a ``MockTransport``.
    """
    if isinstance(value, SharedHttpClient):
        return value
    return SharedHttpClient(transport=value,
                            max_concurrency=max_concurrency,
                            max_connections=max_connections,
                            metrics=metrics)
