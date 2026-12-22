"""Plain-English API errors: every failure answers ``{error, kind}``.

Messages are chosen at the failure site and never contain API keys,
upstream response bodies, file paths or stack detail — mirroring the
Java ``ApiScopeExceptionHandler`` contract the UI already reads.
"""

from __future__ import annotations


class ApiError(Exception):
    """An error that maps directly to an HTTP ``{error, kind}`` response."""

    def __init__(self, status: int, message: str, kind: str,
                 retry_after_seconds: int | None = None) -> None:
        super().__init__(message)
        self.status = status
        self.message = message
        self.kind = kind
        # 503s carry Retry-After (the ASGI layer adds the header);
        # a plain default keeps clients from hammering a busy or
        # not-ready service.
        self.retry_after_seconds = (
            retry_after_seconds if retry_after_seconds is not None
            else 5 if status == 503 else None)

    def body(self) -> dict[str, str]:
        return {"error": self.message, "kind": self.kind}


def validation_error(message: str) -> ApiError:
    return ApiError(400, message, "validation")


def unauthorized_error() -> ApiError:
    return ApiError(
        401,
        "Unauthorized — this internal API needs a valid "
        "X-APIScope-AI-Token header.",
        "unauthorized",
    )
