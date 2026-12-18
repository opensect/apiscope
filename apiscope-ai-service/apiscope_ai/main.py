"""FastAPI application factory for the APIScope AI service.

Run with ``python -m apiscope_ai`` (binds ``APISCOPE_AI_HOST`` /
``APISCOPE_AI_PORT``) or ``uvicorn apiscope_ai.main:app``.
"""

from __future__ import annotations

import hmac
import logging
from contextlib import asynccontextmanager
from typing import Optional

import httpx
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import __version__
from .api.auth import TOKEN_HEADER
from .api.routes import build_router
from .errors import ApiError, unauthorized_error
from .services import Services, build_services
from .settings import Settings

log = logging.getLogger("apiscope_ai")


def create_app(settings: Optional[Settings] = None,
               transport: Optional[httpx.AsyncBaseTransport] = None,
               services: Optional[Services] = None) -> FastAPI:
    resolved = settings or Settings.from_env()
    built = services or build_services(resolved, transport=transport)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        await built.index.start()
        try:
            yield
        finally:
            await built.index.stop()

    app = FastAPI(title="APIScope AI Service", version=__version__,
                  lifespan=lifespan, docs_url=None, redoc_url=None,
                  openapi_url=None)
    app.state.services = built
    app.state.settings = resolved

    @app.middleware("http")
    async def auth_guard(request: Request, call_next):
        # Auth runs before routing/body validation: an unauthenticated
        # internal request is always 401, never a validation error.
        if resolved.token and request.url.path.startswith("/internal/v1/"):
            presented = request.headers.get(TOKEN_HEADER) or ""
            if not hmac.compare_digest(
                    presented.encode("utf-8"),
                    resolved.token.encode("utf-8")):
                error = unauthorized_error()
                return JSONResponse(status_code=error.status,
                                    content=error.body())
        return await call_next(request)

    @app.exception_handler(ApiError)
    async def api_error_handler(_request: Request,
                                ex: ApiError) -> JSONResponse:
        return JSONResponse(status_code=ex.status, content=ex.body())

    @app.exception_handler(RequestValidationError)
    async def validation_handler(
            _request: Request,
            ex: RequestValidationError) -> JSONResponse:
        messages = []
        for error in ex.errors():
            location = [str(part) for part in error.get("loc", ())
                        if part not in ("body", "query", "path")]
            message = str(error.get("msg", "Validation failed"))
            if message.startswith("Value error, "):
                message = message[len("Value error, "):]
            # Never echo submitted values (keys ride in some bodies).
            messages.append(
                f"{'.'.join(location)}: {message}" if location else message)
        return JSONResponse(
            status_code=400,
            content={"error": "; ".join(messages) or "Validation failed",
                     "kind": "validation"})

    @app.exception_handler(StarletteHTTPException)
    async def http_error_handler(
            _request: Request,
            ex: StarletteHTTPException) -> JSONResponse:
        if ex.status_code >= 500:
            return JSONResponse(
                status_code=ex.status_code,
                content={"error": "An unexpected error occurred. "
                                  "Please try again later.",
                         "kind": "server-error"})
        detail = ex.detail if isinstance(ex.detail, str) and ex.detail \
            else "Request failed"
        return JSONResponse(status_code=ex.status_code,
                            content={"error": detail,
                                     "kind": "client-error"})

    @app.exception_handler(Exception)
    async def unexpected_handler(_request: Request,
                                 ex: Exception) -> JSONResponse:
        log.error("Unexpected error handling request: %s",
                  type(ex).__name__)
        return JSONResponse(
            status_code=500,
            content={"error": "An unexpected error occurred. "
                              "Please try again later.",
                     "kind": "server-error"})

    app.include_router(build_router(built))
    return app


app = create_app()
