"""Internal API routes (exact contract the Java client is built to).

- ``GET  /health`` — unauthenticated liveness, minimal ``{status:"ok"}``.
- ``GET  /ready`` — unauthenticated readiness: 200 once startup load
  finished, 503 while loading/shutting down.
- ``GET  /internal/v1/index`` — state + effective chat/embedding.
- ``GET  /internal/v1/metrics`` — counters (authenticated).
- ``POST /internal/v1/documents/sync`` — full-set sync, 202.
- ``POST /internal/v1/index/reindex`` — re-embed retained docs, 202.
- ``POST /internal/v1/chat`` / ``/chat/stream`` (SSE).
- ``POST /internal/v1/mock-data``.
- ``GET|POST /internal/v1/models``.
- ``GET  /internal/v1/config``; ``POST .../config/chat|embedding``
  and ``.../clear`` (embedding changes trigger a background reindex).
- ``GET  /internal/v1/usage``; ``POST .../usage/reset``.

Every error answers plain-English ``{error, kind}``. Auth and body
caps are enforced by the ASGI layer before these handlers run.
"""

from __future__ import annotations

from typing import Optional

from ..errors import validation_error
from ..index.documents import Document
from ..mock.endpoint import parse_endpoint
from ..services import Services
from .asgi import Request, Response, Router
from .schemas import (parse_apply_config_request, parse_chat_request,
                      parse_documents_sync, parse_json_body,
                      parse_mock_data_request, parse_models_request)

MAX_PROVIDER_LENGTH = 50
MAX_API_KEY_LENGTH = 4096
MAX_MOCK_PATH_LENGTH = 1000


def build_router(services: Services) -> Router:
    router = Router()

    async def health(_request: Request) -> Response:
        return Response.json({"status": "ok"})

    async def ready(_request: Request) -> Response:
        if services.ready:
            return Response.json(
                {"status": "ready",
                 "indexState": services.index.state})
        return Response.json(
            {"status": "not-ready",
             "indexState": services.index.state}, status=503)

    async def index_status(_request: Request) -> Response:
        return Response.json(services.index.status())

    async def metrics(_request: Request) -> Response:
        payload = services.metrics.snapshot()
        payload["index"] = {
            "state": services.index.state,
            "documentCount": services.index.document_count,
            "retainedDocumentCount":
                services.index.retained_document_count,
        }
        # Additive: queue depth + index state at the top level too.
        payload["indexState"] = services.index.state
        payload["queue"] = {
            **services.http.queue_depth(),
            "indexPending": services.index.queue_depth,
        }
        payload["ready"] = services.ready
        return Response.json(payload)

    async def documents_sync(request: Request) -> Response:
        body = parse_documents_sync(parse_json_body(request.body))
        documents = [
            Document(id=item.id, text=item.text,
                     metadata=dict(item.metadata or {}))
            for item in body.documents
        ]
        result = await services.index.sync_async(
            documents, body.fingerprint, force=body.force)
        return Response.json(result, status=202)

    async def reindex(_request: Request) -> Response:
        return Response.json(services.index.reindex(), status=202)

    async def chat(request: Request) -> Response:
        body = parse_chat_request(parse_json_body(request.body))
        history = [{"role": turn.role, "content": turn.content}
                   for turn in body.history]
        return Response.json(
            await services.chat.answer(body.question, history))

    async def chat_stream(request: Request) -> Response:
        body = parse_chat_request(parse_json_body(request.body))
        history = [{"role": turn.role, "content": turn.content}
                   for turn in body.history]

        async def events():
            stream = services.chat.stream_events(
                body.question, history)
            completed = False
            try:
                async for event_type, data in stream:
                    yield _sse(event_type, data).encode("utf-8")
                completed = True
            finally:
                await stream.aclose()
            if completed:
                yield _sse("done", "[DONE]").encode("utf-8")

        return Response(
            stream=events(),
            content_type="text/event-stream; charset=utf-8",
            headers={"Cache-Control": "no-cache",
                     "X-Accel-Buffering": "no"})

    async def mock_data(request: Request) -> Response:
        body = parse_mock_data_request(parse_json_body(request.body))
        endpoint = parse_endpoint(body.endpoint)
        if endpoint.http_method and len(endpoint.http_method) > 10:
            raise validation_error("httpMethod is too long.")
        if endpoint.path and len(endpoint.path) > MAX_MOCK_PATH_LENGTH:
            raise validation_error("path is too long.")
        if not endpoint.http_method or not endpoint.http_method.strip() \
                or not endpoint.path or not endpoint.path.strip():
            raise validation_error(
                "endpoint.httpMethod and endpoint.path are required.")
        return Response.json(await services.mock_data.generate(endpoint))

    async def models(request: Request) -> Response:
        provider = request.query.get("provider")
        _check_provider_length(provider)
        return Response.json(
            await services.catalogs.list_models(provider))

    async def models_with_entered_key(request: Request) -> Response:
        body = parse_models_request(
            parse_json_body(request.body, optional=True))
        provider = body.provider if body else None
        api_key = body.api_key if body else None
        _check_provider_length(provider)
        if api_key is not None and len(api_key) > MAX_API_KEY_LENGTH:
            raise validation_error(
                "The API key is too long. Check you pasted only the key.")
        return Response.json(
            await services.catalogs.list_models(provider, api_key))

    async def config(_request: Request) -> Response:
        return Response.json(services.runtime.view())

    async def apply_chat(request: Request) -> Response:
        body = parse_apply_config_request(
            parse_json_body(request.body, optional=True))
        side = services.runtime.apply_chat(
            body.provider if body else None,
            body.model if body else None,
            body.api_key if body else None)
        return Response.json({
            "side": side,
            "message": f"Chat is now using {side['provider']} "
                       f"({side['model']}). This is kept in memory only "
                       "— restarting the AI service reverts to the "
                       "environment configuration.",
        })

    async def apply_embedding(request: Request) -> Response:
        body = parse_apply_config_request(
            parse_json_body(request.body, optional=True))
        side = services.runtime.apply_embedding(
            body.provider if body else None,
            body.model if body else None,
            body.api_key if body else None)
        services.index.reindex()
        return Response.json({
            "side": side,
            "reindexTriggered": True,
            "message": f"Embeddings are now using {side['provider']} "
                       f"({side['model']}). Reindexing in the "
                       "background — AI Chat shows the index state. "
                       "Kept in memory only; restart reverts to the "
                       "environment configuration.",
        })

    async def clear_chat(_request: Request) -> Response:
        side = services.runtime.clear_chat()
        return Response.json({
            "side": side,
            "message": "Runtime chat configuration cleared — the "
                       "environment configuration applies again.",
        })

    async def clear_embedding(_request: Request) -> Response:
        side = services.runtime.clear_embedding()
        services.index.reindex()
        return Response.json({
            "side": side,
            "reindexTriggered": True,
            "message": "Runtime embedding configuration cleared — "
                       "reindexing with the environment embedding "
                       "model in the background.",
        })

    async def usage(_request: Request) -> Response:
        return Response.json(services.usage.snapshot())

    async def usage_reset(_request: Request) -> Response:
        services.usage.reset()
        return Response.json(
            {"message": "LLM usage counters cleared.",
             "usage": services.usage.snapshot()})

    router.add("GET", "/health", health)
    router.add("GET", "/ready", ready)
    router.add("GET", "/internal/v1/index", index_status)
    router.add("GET", "/internal/v1/metrics", metrics)
    router.add("POST", "/internal/v1/documents/sync", documents_sync,
               large_body=True)
    router.add("POST", "/internal/v1/index/reindex", reindex)
    router.add("POST", "/internal/v1/chat", chat)
    router.add("POST", "/internal/v1/chat/stream", chat_stream)
    router.add("POST", "/internal/v1/mock-data", mock_data)
    router.add("GET", "/internal/v1/models", models)
    router.add("POST", "/internal/v1/models", models_with_entered_key)
    router.add("GET", "/internal/v1/config", config)
    router.add("POST", "/internal/v1/config/chat", apply_chat)
    router.add("POST", "/internal/v1/config/embedding", apply_embedding)
    router.add("POST", "/internal/v1/config/chat/clear", clear_chat)
    router.add("POST", "/internal/v1/config/embedding/clear",
               clear_embedding)
    router.add("GET", "/internal/v1/usage", usage)
    router.add("POST", "/internal/v1/usage/reset", usage_reset)
    return router


def _check_provider_length(provider: Optional[str]) -> None:
    if provider is not None and len(provider) > MAX_PROVIDER_LENGTH:
        raise validation_error("provider is too long.")


def _sse(event_type: str, data: str) -> str:
    """One SSE event; multi-line data stays intact across data: lines."""
    lines = "".join(f"data: {line}\n" for line in data.split("\n"))
    return f"event: {event_type}\n{lines}\n"
