"""Shared-secret guard for the internal API.

When ``APISCOPE_AI_TOKEN`` is set, every ``/internal/v1/*`` request
must carry it in the ``X-APIScope-AI-Token`` header (constant-time
compare); otherwise 401 ``{error, kind:"unauthorized"}``.
``GET /health`` and ``GET /ready`` stay unauthenticated and minimal.
The check runs in the ASGI layer before routing/body validation.
"""

from __future__ import annotations

import hmac
from typing import Optional

TOKEN_HEADER = "X-APIScope-AI-Token"


def token_matches(presented: Optional[str],
                  configured_token: Optional[str]) -> bool:
    if not configured_token:
        return True
    return hmac.compare_digest((presented or "").encode("utf-8"),
                               configured_token.encode("utf-8"))
