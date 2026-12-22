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

Decompression safety: every call sends ``Accept-Encoding: identity``
and a non-identity ``Content-Encoding`` response is rejected before
its body is read, so a compressed (gzip-bomb) upstream body can
never expand past the byte caps inside httpx decompression
(CVE-2026-142228/142229 class). Overall deadlines: a non-stream
call plus its semaphore wait share one ``asyncio.timeout`` budget
derived from the configured per-call timeout; a streaming call
bounds only the semaphore wait the same way (the stream itself is
bounded by the line/total caps and the per-read timeout).
"""

from __future__ import annotations

import asyncio
import logging
from contextlib import asynccontextmanager
from typing import AsyncIterator, Optional, Protocol

from .observability import Metrics, current_correlation_id

log = logging.getLogger("apiscope_ai.transport")

DEFAULT_MAX_RESPONSE_BYTES = 8 * 1024 * 1024
DEFAULT_MAX_STREAM_LINE_BYTES = 1024 * 1024
DEFAULT_MAX_STREAM_TOTAL_BYTES = 16 * 1024 * 1024


class TransportError(Exception):
    """A provider HTTP call failed at the transport level.

    ``kind`` is ``timeout`` (overall deadline), ``busy`` (semaphore
    wait expired), ``unreachable``, ``too_large``, ``bad_encoding``
    (non-identity Content-Encoding) or ``closed``; the message never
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


def _identity_headers(headers: Optional[dict]) -> dict:
    """Caller headers with Accept-Encoding forced to identity."""
    merged = {name: value for name, value in (headers or {}).items()
              if name.lower() != "accept-encoding"}
    merged["Accept-Encoding"] = "identity"
    return merged


def _reject_encoded(headers) -> None:
    """Reject a compressed response before any body byte is read."""
    try:
        encoding = headers.get("content-encoding", "") or ""
    except AttributeError:
        encoding = ""
    tokens = [token.strip().lower()
              for token in str(encoding).split(",") if token.strip()]
    if tokens and tokens != ["identity"]:
        raise TransportError("bad_encoding")


class _CappedStreamResponse:
    """Streaming response with line/total byte caps.

    ``aiter_lines`` runs over ``aiter_bytes`` so one endless line is
    rejected at the cap instead of buffered whole by httpx first.
    """

    def __init__(self, response, max_line_bytes, max_total_bytes):
        self._response = response
        self._max_line = max(1, max_line_bytes)
        self._max_total = max(1, max_total_bytes)
        self.status_code = response.status_code
        self.headers = response.headers

    async def aiter_bytes(self):
        total = 0
        async for chunk in self._response.aiter_bytes():
            total += len(chunk)
            if total > self._max_total:
                raise TransportError("too_large")
            yield chunk

    async def aiter_lines(self):
        buffer = bytearray()
        async for chunk in self.aiter_bytes():
            buffer.extend(chunk)
            while True:
                newline = buffer.find(b"\n")
                if newline < 0:
                    break
                line = bytes(buffer[:newline])
                del buffer[:newline + 1]
                if len(line) > self._max_line:
                    raise TransportError("too_large")
                yield line.rstrip(b"\r").decode("utf-8", "replace")
            if len(buffer) > self._max_line:
                raise TransportError("too_large")
        if buffer:
            yield bytes(buffer).rstrip(b"\r").decode("utf-8", "replace")

    async def aread(self):
        """Read up to the cap; error bodies are discarded by callers,
        so truncation keeps the HTTP status the reported failure."""
        body = bytearray()
        try:
            async for chunk in self.aiter_bytes():
                body.extend(chunk)
        except TransportError:
            return bytes(body[:self._max_total])
        return bytes(body)


class SharedHttpClient:
    """One pooled httpx client + provider concurrency semaphore."""

    def __init__(self, transport=None, max_concurrency: int = 8,
                 max_connections: int = 20,
                 metrics: Optional[Metrics] = None,
                 max_response_bytes: int = DEFAULT_MAX_RESPONSE_BYTES,
                 max_stream_line_bytes: int =
                 DEFAULT_MAX_STREAM_LINE_BYTES,
                 max_stream_total_bytes: int =
                 DEFAULT_MAX_STREAM_TOTAL_BYTES) -> None:
        self._transport = transport
        self._max_connections = max(1, max_connections)
        self._metrics = metrics
        self._max_response_bytes = max(1, max_response_bytes)
        self._max_stream_line_bytes = max(1, max_stream_line_bytes)
        self._max_stream_total_bytes = max(1, max_stream_total_bytes)
        self._active = 0
        self._waiting = 0
        self._max_concurrency = max(1, max_concurrency)
        self._semaphore = asyncio.Semaphore(self._max_concurrency)
        self._client = None
        self._closed = False

    @property
    def closed(self) -> bool:
        return self._closed

    @property
    def active(self) -> int:
        return self._active

    @property
    def waiting(self) -> int:
        """Calls currently queued on the provider semaphore."""
        return self._waiting

    def queue_depth(self) -> dict:
        return {"providerActive": self._active,
                "providerWaiting": self._waiting,
                "providerMaxConcurrency": self._max_concurrency}

    async def _acquire(self) -> None:
        self._waiting += 1
        try:
            await self._semaphore.acquire()
        finally:
            self._waiting -= 1

    def reopen(self) -> None:
        """Explicit restart after aclose (service start-after-stop)."""
        self._closed = False

    def _get_client(self):
        if self._closed:
            raise TransportError("closed")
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
                headers={"Accept-Encoding": "identity"},
            )
        return self._client

    async def post(self, url: str, *, json: dict, headers: dict,
                   timeout_seconds: float, label: str):
        """POST JSON; returns the response with a size-capped body.

        One overall deadline (the configured timeout) covers the
        semaphore wait plus the call: expiry while queued is
        ``busy`` (503 upstream), expiry mid-call is ``timeout``
        (504 upstream). The httpx per-phase timeouts still apply
        inside that budget.
        """
        import httpx

        budget = max(0.001, float(timeout_seconds))
        acquired = False
        try:
            async with asyncio.timeout(budget):
                await self._acquire()
                acquired = True
                self._active += 1
                try:
                    async with self._get_client().stream(
                            "POST", url, json=json,
                            headers=_identity_headers(headers),
                            timeout=http_timeout(timeout_seconds)
                            ) as resp:
                        _reject_encoded(resp.headers)
                        body = bytearray()
                        async for chunk in resp.aiter_bytes():
                            body.extend(chunk)
                            if len(body) > self._max_response_bytes:
                                self._record(label, failed=True)
                                raise TransportError("too_large")
                        response = httpx.Response(
                            resp.status_code, headers=resp.headers,
                            content=bytes(body), request=resp.request)
                finally:
                    self._active -= 1
        except TimeoutError:
            self._record(label, failed=True)
            raise TransportError(
                "timeout" if acquired else "busy") from None
        except TransportError as error:
            if error.kind == "bad_encoding":
                self._record(label, failed=True)
            raise
        except httpx.TimeoutException:
            self._record(label, failed=True)
            raise TransportError("timeout") from None
        except httpx.HTTPError:
            self._record(label, failed=True)
            raise TransportError("unreachable") from None
        finally:
            if acquired:
                self._semaphore.release()
        self._record(label, failed=response.status_code >= 400)
        return response

    @asynccontextmanager
    async def stream(self, method: str, url: str, *,
                     json: Optional[dict] = None,
                     headers: Optional[dict] = None,
                     timeout_seconds: float,
                     label: str) -> AsyncIterator:
        """Stream a request; the semaphore is held for the stream.

        Only the semaphore wait is deadline-bounded here (expiry is
        ``busy``); a legitimately long stream is bounded by the
        line/total byte caps and the httpx per-read timeout.
        """
        import httpx

        budget = max(0.001, float(timeout_seconds))
        try:
            async with asyncio.timeout(budget):
                await self._acquire()
        except TimeoutError:
            self._record(label, failed=True)
            raise TransportError("busy") from None
        recorded = False
        self._active += 1
        try:
            async with self._get_client().stream(
                    method, url, json=json,
                    headers=_identity_headers(headers),
                    timeout=http_timeout(timeout_seconds)) as resp:
                _reject_encoded(resp.headers)
                recorded = True
                self._record(label,
                             failed=resp.status_code >= 400)
                yield _CappedStreamResponse(
                    resp, self._max_stream_line_bytes,
                    self._max_stream_total_bytes)
        except TransportError:
            if not recorded:
                self._record(label, failed=True)
            raise
        except httpx.TimeoutException:
            if not recorded:
                self._record(label, failed=True)
            raise TransportError("timeout") from None
        except httpx.HTTPError:
            if not recorded:
                self._record(label, failed=True)
            raise TransportError("unreachable") from None
        finally:
            self._active -= 1
            self._semaphore.release()

    def _record(self, label: str, failed: bool) -> None:
        if self._metrics is not None:
            self._metrics.record_provider_call(failed)
        log.debug("provider call label=%s failed=%s correlation_id=%s",
                  label, failed, current_correlation_id() or "-")

    async def aclose(self) -> None:
        """Terminal close: new calls fail with kind ``closed`` instead
        of resurrecting the pool; in-flight calls fail as the pool
        closes under them rather than draining for up to the provider
        timeout during shutdown. ``reopen()`` is the explicit restart."""
        self._closed = True
        if self._client is not None:
            client, self._client = self._client, None
            await client.aclose()


def as_http_client(value, max_concurrency: int = 8,
                   max_connections: int = 20,
                   metrics: Optional[Metrics] = None,
                   max_response_bytes: int = DEFAULT_MAX_RESPONSE_BYTES,
                   max_stream_line_bytes: int =
                   DEFAULT_MAX_STREAM_LINE_BYTES,
                   max_stream_total_bytes: int =
                   DEFAULT_MAX_STREAM_TOTAL_BYTES
                   ) -> SharedHttpClient:
    """Accept a shared client, a raw httpx transport, or None.

    This is the injection seam: production wiring passes the one
    shared client; tests pass a ``MockTransport``.
    """
    if isinstance(value, SharedHttpClient):
        return value
    return SharedHttpClient(
        transport=value,
        max_concurrency=max_concurrency,
        max_connections=max_connections,
        metrics=metrics,
        max_response_bytes=max_response_bytes,
        max_stream_line_bytes=max_stream_line_bytes,
        max_stream_total_bytes=max_stream_total_bytes)
