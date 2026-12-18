"""Internal API routes (exact contract the Java client is built to).

- ``GET  /health`` — unauthenticated, minimal ``{status:"ok"}``.
- ``GET  /internal/v1/index`` — state + effective chat/embedding.
- ``POST /internal/v1/documents/sync`` — full-set sync, 202.
- ``POST /internal/v1/index/reindex`` — re-embed retained docs, 202.
- ``POST /internal/v1/chat`` / ``/chat/stream`` (SSE).
- ``POST /internal/v1/mock-data``.
- ``GET|POST /internal/v1/models``.
- ``GET  /internal/v1/config``; ``POST .../config/chat|embedding``
  and ``.../clear`` (embedding changes trigger a background reindex).
- ``GET  /internal/v1/usage``; ``POST .../usage/reset``.

Every error answers plain-English ``{error, kind}``.
"""

from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, StreamingResponse

from ..errors import validation_error
from ..index.documents import Document
from ..mock.endpoint import parse_endpoint
from ..services import Services
from .auth import require_token
from .schemas import (ApplyConfigRequest, ChatRequest,
                      DocumentsSyncRequest, MockDataRequest, ModelsRequest)

MAX_PROVIDER_LENGTH = 50
MAX_API_KEY_LENGTH = 4096
MAX_MOCK_PATH_LENGTH = 1000


def build_router(services: Services) -> APIRouter:
    router = APIRouter()
    token = services.settings.token

    def guard(request: Request) -> None:
        require_token(request, token)

    @router.get("/health")
    async def health() -> dict:
        return {"status": "ok"}

    @router.get("/internal/v1/index")
    async def index_status(request: Request) -> dict:
        guard(request)
        return services.index.status()

    @router.post("/internal/v1/documents/sync", status_code=202)
    async def documents_sync(request: Request,
                             body: DocumentsSyncRequest) -> JSONResponse:
        guard(request)
        documents = [
            Document(id=item.id, text=item.text,
                     metadata=dict(item.metadata or {}))
            for item in body.documents
        ]
        result = services.index.sync(documents, body.fingerprint,
                                     force=body.force)
        return JSONResponse(status_code=202, content=result)

    @router.post("/internal/v1/index/reindex", status_code=202)
    async def reindex(request: Request) -> JSONResponse:
        guard(request)
        return JSONResponse(status_code=202,
                            content=services.index.reindex())

    @router.post("/internal/v1/chat")
    async def chat(request: Request, body: ChatRequest) -> dict:
        guard(request)
        history = [turn.model_dump() for turn in body.history]
        return await services.chat.answer(body.question, history)

    @router.post("/internal/v1/chat/stream")
    async def chat_stream(request: Request,
                          body: ChatRequest) -> StreamingResponse:
        guard(request)
        history = [turn.model_dump() for turn in body.history]

        async def events():
            async for event_type, data in services.chat.stream_events(
                    body.question, history):
                yield _sse(event_type, data)
            yield _sse("done", "[DONE]")

        return StreamingResponse(
            events(), media_type="text/event-stream",
            headers={"Cache-Control": "no-cache",
                     "X-Accel-Buffering": "no"})

    @router.post("/internal/v1/mock-data")
    async def mock_data(request: Request,
                        body: MockDataRequest) -> dict:
        guard(request)
        endpoint = parse_endpoint(body.endpoint)
        if endpoint.http_method and len(endpoint.http_method) > 10:
            raise validation_error("httpMethod is too long.")
        if endpoint.path and len(endpoint.path) > MAX_MOCK_PATH_LENGTH:
            raise validation_error("path is too long.")
        if not endpoint.http_method or not endpoint.http_method.strip() \
                or not endpoint.path or not endpoint.path.strip():
            raise validation_error(
                "endpoint.httpMethod and endpoint.path are required.")
        return await services.mock_data.generate(endpoint)

    @router.get("/internal/v1/models")
    async def models(request: Request,
                     provider: Optional[str] = None) -> dict:
        guard(request)
        _check_provider_length(provider)
        return await services.catalogs.list_models(provider)

    @router.post("/internal/v1/models")
    async def models_with_entered_key(
            request: Request,
            body: Optional[ModelsRequest] = None) -> dict:
        guard(request)
        provider = body.provider if body else None
        api_key = body.apiKey if body else None
        _check_provider_length(provider)
        if api_key is not None and len(api_key) > MAX_API_KEY_LENGTH:
            raise validation_error(
                "The API key is too long. Check you pasted only the key.")
        return await services.catalogs.list_models(provider, api_key)

    @router.get("/internal/v1/config")
    async def config(request: Request) -> dict:
        guard(request)
        return services.runtime.view()

    @router.post("/internal/v1/config/chat")
    async def apply_chat(request: Request,
                         body: Optional[ApplyConfigRequest] = None) -> dict:
        guard(request)
        side = services.runtime.apply_chat(
            body.provider if body else None,
            body.model if body else None,
            body.apiKey if body else None)
        return {
            "side": side,
            "message": f"Chat is now using {side['provider']} "
                       f"({side['model']}). This is kept in memory only "
                       "— restarting the AI service reverts to the "
                       "environment configuration.",
        }

    @router.post("/internal/v1/config/embedding")
    async def apply_embedding(
            request: Request,
            body: Optional[ApplyConfigRequest] = None) -> dict:
        guard(request)
        side = services.runtime.apply_embedding(
            body.provider if body else None,
            body.model if body else None,
            body.apiKey if body else None)
        services.index.reindex()
        return {
            "side": side,
            "reindexTriggered": True,
            "message": f"Embeddings are now using {side['provider']} "
                       f"({side['model']}). Reindexing in the "
                       "background — AI Chat shows the index state. "
                       "Kept in memory only; restart reverts to the "
                       "environment configuration.",
        }

    @router.post("/internal/v1/config/chat/clear")
    async def clear_chat(request: Request) -> dict:
        guard(request)
        side = services.runtime.clear_chat()
        return {
            "side": side,
            "message": "Runtime chat configuration cleared — the "
                       "environment configuration applies again.",
        }

    @router.post("/internal/v1/config/embedding/clear")
    async def clear_embedding(request: Request) -> dict:
        guard(request)
        side = services.runtime.clear_embedding()
        services.index.reindex()
        return {
            "side": side,
            "reindexTriggered": True,
            "message": "Runtime embedding configuration cleared — "
                       "reindexing with the environment embedding "
                       "model in the background.",
        }

    @router.get("/internal/v1/usage")
    async def usage(request: Request) -> dict:
        guard(request)
        return services.usage.snapshot()

    @router.post("/internal/v1/usage/reset")
    async def usage_reset(request: Request) -> dict:
        guard(request)
        services.usage.reset()
        return {"message": "LLM usage counters cleared.",
                "usage": services.usage.snapshot()}

    return router


def _check_provider_length(provider: Optional[str]) -> None:
    if provider is not None and len(provider) > MAX_PROVIDER_LENGTH:
        raise validation_error("provider is too long.")


def _sse(event_type: str, data: str) -> str:
    """One SSE event; multi-line data stays intact across data: lines."""
    lines = "".join(f"data: {line}\n" for line in data.split("\n"))
    return f"event: {event_type}\n{lines}\n"
