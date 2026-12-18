"""ASGI application factory for the APIScope AI service.

Run with ``python -m apiscope_ai`` (binds ``APISCOPE_AI_HOST`` /
``APISCOPE_AI_PORT``) or ``uvicorn apiscope_ai.main:app``. The
module-level ``app`` is built lazily on first access so importing
this module stays cheap (no service construction, no DB load).
"""

from __future__ import annotations

from typing import Optional

from .api.asgi import AsgiApp
from .api.routes import build_router
from .services import Services, build_services
from .settings import Settings


def create_app(settings: Optional[Settings] = None,
               transport=None,
               services: Optional[Services] = None) -> AsgiApp:
    """Build the ASGI app. ``transport`` injects a stub provider
    transport in tests; production uses the shared connection pool."""
    resolved = settings or Settings.from_env()
    built = services or build_services(resolved, transport=transport)
    app = AsgiApp(
        build_router(built),
        token=resolved.token,
        max_body_bytes=resolved.max_body_bytes,
        metrics=built.metrics,
        on_startup=built.start,
        on_shutdown=built.stop,
    )
    app.services = built  # type: ignore[attr-defined]
    app.settings = resolved  # type: ignore[attr-defined]
    return app


def __getattr__(name: str):
    if name == "app":
        return create_app()
    raise AttributeError(f"module {__name__!r} has no attribute {name!r}")
