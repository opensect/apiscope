"""Shared-secret guard for the internal API.

When ``APISCOPE_AI_TOKEN`` is set, every ``/internal/v1/*`` request
must carry it in the ``X-APIScope-AI-Token`` header (constant-time
compare); otherwise 401 ``{error, kind:"unauthorized"}``.
``GET /health`` stays unauthenticated and minimal.
"""

from __future__ import annotations

import hmac
from typing import Optional

from fastapi import Request

from ..errors import unauthorized_error

TOKEN_HEADER = "X-APIScope-AI-Token"


def require_token(request: Request, configured_token: Optional[str]) -> None:
    if not configured_token:
        return
    presented = request.headers.get(TOKEN_HEADER) or ""
    if not hmac.compare_digest(presented.encode("utf-8"),
                               configured_token.encode("utf-8")):
        raise unauthorized_error()
