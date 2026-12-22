"""Small direct ASGI application (no web framework).

Routing is an exact-match table — this internal API has fixed paths
and no path parameters, so a framework router would only add import
time. Responsibilities kept here, in order, for every request:

1. correlation ID (accept ``X-Correlation-ID``/``X-Request-ID``,
   echo it on the response, include it in the request log line);
2. auth before routing/body validation — an unauthenticated
   ``/internal/v1/*`` request is always 401, never a 404/400;
3. payload cap while reading the body (413 ``payload-too-large``);
4. dispatch, ``{error, kind}`` mapping, metrics, structured log.

Lifespan startup/shutdown delegate to the services wiring.
"""

from __future__ import annotations

import json
import logging
import time
from dataclasses import dataclass, field
from typing import AsyncIterator, Awaitable, Callable, Optional
from urllib.parse import parse_qs

from ..errors import ApiError, unauthorized_error
from ..observability import (Metrics, clean_log_value,
                             new_correlation_id,
                             reset_correlation_id,
                             sanitise_correlation_id,
                             set_correlation_id)
from .auth import TOKEN_HEADER, token_matches

log = logging.getLogger("apiscope_ai.http")

# Non-sync bodies (chat/mock/models/config) are small by contract;
# only documents/sync gets the full configured cap.
SMALL_BODY_CAP_BYTES = 1024 * 1024


@dataclass
class Request:
    method: str
    path: str
    query: dict[str, str]
    headers: dict[str, str]  # lower-cased names
    body: bytes
    correlation_id: str


@dataclass
class Response:
    status: int = 200
    body: bytes = b""
    content_type: str = "application/json"
    headers: dict[str, str] = field(default_factory=dict)
    stream: Optional[AsyncIterator[bytes]] = None

    @classmethod
    def json(cls, payload: dict, status: int = 200) -> "Response":
        return cls(status=status, body=json.dumps(
            payload, ensure_ascii=False, allow_nan=False,
            separators=(",", ":")).encode("utf-8"))

    @classmethod
    def error(cls, error: ApiError) -> "Response":
        response = cls.json(error.body(), status=error.status)
        if error.retry_after_seconds is not None:
            response.headers["Retry-After"] = str(
                error.retry_after_seconds)
        return response


Handler = Callable[[Request], Awaitable[Response]]


@dataclass(frozen=True)
class Route:
    method: str
    path: str
    handler: Handler
    large_body: bool = False


class Router:
    def __init__(self) -> None:
        self.routes: list[Route] = []

    def add(self, method: str, path: str, handler: Handler,
            large_body: bool = False) -> None:
        self.routes.append(Route(method, path, handler, large_body))

    def match(self, method: str, path: str) -> tuple[Optional[Route],
                                                      list[str]]:
        allowed: list[str] = []
        for route in self.routes:
            if route.path != path:
                continue
            allowed.append(route.method)
            if route.method == method or (
                    method == "HEAD" and route.method == "GET"):
                return route, allowed
        return None, allowed

    def has_path(self, path: str) -> bool:
        return any(route.path == path for route in self.routes)


class _Disconnected:
    """Sentinel: client disconnected while the body was read.

    Dispatch aborts — the handler never runs for a request nobody
    is waiting for (and no provider call is spent on it).
    """


DISCONNECTED = _Disconnected()


class AsgiApp:
    """ASGI callable: lifespan + http scopes."""

    def __init__(self, router: Router, *, token: Optional[str],
                 max_body_bytes: int, metrics: Metrics,
                 on_startup: Callable[[], Awaitable[None]],
                 on_shutdown: Callable[[], Awaitable[None]]) -> None:
        self._router = router
        self._token = token
        self._max_body_bytes = max_body_bytes
        self._metrics = metrics
        self._on_startup = on_startup
        self._on_shutdown = on_shutdown

    async def __call__(self, scope, receive, send) -> None:
        if scope["type"] == "lifespan":
            await self._lifespan(receive, send)
        elif scope["type"] == "http":
            await self._http(scope, receive, send)
        else:  # websocket etc.: not part of this API
            await send({"type": "websocket.close", "code": 1008})

    async def _lifespan(self, receive, send) -> None:
        while True:
            message = await receive()
            if message["type"] == "lifespan.startup":
                try:
                    await self._on_startup()
                except Exception:
                    log.exception("AI service startup failed")
                    await send({"type": "lifespan.startup.failed"})
                    return
                await send({"type": "lifespan.startup.complete"})
            elif message["type"] == "lifespan.shutdown":
                try:
                    await self._on_shutdown()
                except Exception:
                    log.exception("AI service shutdown failed")
                await send({"type": "lifespan.shutdown.complete"})
                return

    async def _http(self, scope, receive, send) -> None:
        started = time.perf_counter()
        headers = {name.decode("latin-1").lower():
                   value.decode("latin-1")
                   for name, value in scope.get("headers", [])}
        correlation_id = (
            sanitise_correlation_id(headers.get("x-correlation-id"))
            or sanitise_correlation_id(headers.get("x-request-id"))
            or new_correlation_id())
        token = set_correlation_id(correlation_id)
        method = scope.get("method", "GET").upper()
        path = scope.get("path", "/")
        status = 500
        try:
            response = await self._dispatch(
                scope, receive, method, path, headers, correlation_id)
            if response is None:  # disconnected during body read
                status = 499
                return
            status = response.status
            await self._send(send, response, method, correlation_id)
        except Exception:
            log.exception("Unexpected error handling request "
                          "method=%s path=%s correlation_id=%s",
                          clean_log_value(method),
                          clean_log_value(path), correlation_id)
            status = 500
            try:
                await self._send(send, Response.json(
                    {"error": "An unexpected error occurred. "
                              "Please try again later.",
                     "kind": "server-error"}, status=500),
                    method, correlation_id)
            except Exception:
                pass  # client already gone; nothing more to send
        finally:
            duration_ms = (time.perf_counter() - started) * 1000
            self._metrics.record_http(status, duration_ms)
            # Structured request line: no query, headers or body, so
            # keys in bodies/headers can never reach the log.
            log.info("request method=%s path=%s status=%d "
                     "duration_ms=%.1f correlation_id=%s",
                     clean_log_value(method), clean_log_value(path),
                     status, duration_ms, correlation_id)
            reset_correlation_id(token)

    async def _dispatch(self, scope, receive, method: str, path: str,
                        headers: dict[str, str],
                        correlation_id: str) -> Response:
        # Auth before routing and before reading the body.
        if path.startswith("/internal/v1/") and self._token:
            if not token_matches(headers.get(TOKEN_HEADER.lower()),
                                 self._token):
                return Response.error(unauthorized_error())

        route, allowed = self._router.match(method, path)
        if route is None:
            if allowed:
                if method == "OPTIONS":
                    return Response(status=200, body=b"",
                                    headers={"Allow":
                                             ", ".join(allowed)})
                response = Response.json(
                    {"error": "Method Not Allowed",
                     "kind": "client-error"}, status=405)
                response.headers["Allow"] = ", ".join(allowed)
                return response
            # Trailing-slash redirect, as the old framework did.
            trimmed = path.rstrip("/") or "/"
            if trimmed != path and self._router.has_path(trimmed):
                query = scope.get("query_string", b"").decode("latin-1")
                location = trimmed + (f"?{query}" if query else "")
                return Response(status=307, body=b"",
                                headers={"Location": location})
            return Response.json(
                {"error": "Not Found", "kind": "client-error"},
                status=404)

        cap = (self._max_body_bytes if route.large_body
               else min(self._max_body_bytes, SMALL_BODY_CAP_BYTES))
        body = await self._read_body(receive, headers, cap)
        if body is DISCONNECTED:
            return None
        if body is None:
            return Response.json(
                {"error": "Request body is too large. Send a smaller "
                          "request, or raise APISCOPE_AI_MAX_BODY_BYTES "
                          "on the AI service.",
                 "kind": "payload-too-large"}, status=413)

        query = {name: values[0] for name, values in parse_qs(
            scope.get("query_string", b"").decode("utf-8", "replace"),
            keep_blank_values=True).items()}
        request = Request(method=method, path=path, query=query,
                          headers=headers, body=body,
                          correlation_id=correlation_id)
        try:
            return await route.handler(request)
        except ApiError as error:
            return Response.error(error)

    async def _read_body(self, receive, headers: dict[str, str],
                         cap: int):
        declared = headers.get("content-length")
        if declared is not None:
            try:
                if int(declared) > cap:
                    return None
            except ValueError:
                pass  # malformed length: the streaming cap still applies
        chunks: list[bytes] = []
        total = 0
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return DISCONNECTED
            if message["type"] != "http.request":
                continue
            chunk = message.get("body", b"")
            total += len(chunk)
            if total > cap:
                return None
            chunks.append(chunk)
            if not message.get("more_body", False):
                return b"".join(chunks)

    async def _send(self, send, response: Response, method: str,
                    correlation_id: str) -> None:
        headers = [(b"content-type",
                    response.content_type.encode("latin-1")),
                   (b"x-correlation-id",
                    correlation_id.encode("latin-1"))]
        present = {name.lower() for name in response.headers}
        if response.status == 503 and "retry-after" not in present:
            headers.append((b"retry-after", b"5"))
        if response.status == 401 \
                and "www-authenticate" not in present:
            headers.append(
                (b"www-authenticate",
                 b'Token realm="apiscope-ai"'))
        for name, value in response.headers.items():
            headers.append((name.lower().encode("latin-1"),
                            value.encode("latin-1")))
        if response.stream is None:
            headers.append((b"content-length",
                            str(len(response.body)).encode("latin-1")))
        await send({"type": "http.response.start",
                    "status": response.status, "headers": headers})
        if response.stream is not None:
            try:
                async for chunk in response.stream:
                    await send({"type": "http.response.body",
                                "body": chunk, "more_body": True})
            finally:
                # SSE teardown: always close the event generator so
                # the provider stream is released on disconnect.
                aclose = getattr(response.stream, "aclose", None)
                if aclose is not None:
                    await aclose()
            await send({"type": "http.response.body", "body": b""})
        else:
            await send({"type": "http.response.body",
                        "body": b"" if method == "HEAD"
                        else response.body})
