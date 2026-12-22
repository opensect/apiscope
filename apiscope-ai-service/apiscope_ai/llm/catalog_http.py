"""One authenticated GET against a provider's list-models API.

Port of Java ``ModelCatalogHttp``: every failure maps to a
plain-English ``ModelCatalogError``; the upstream body is never
included in messages (it can echo request details), headers carrying
the API key are never logged, and the body is read with a hard size
cap instead of being buffered whole.
"""

from __future__ import annotations

import asyncio
from typing import Optional
from urllib.parse import urlparse

from ..errors import ApiError
from ..providers.base import warn_if_plain_http
from ..transport import TransportError, as_http_client

MAX_RESPONSE_BYTES = 4 * 1024 * 1024


class ModelCatalogError(ApiError):
    """List-models failure with the Java kind/status mapping."""

    NOT_CONFIGURED = (503, "llm-not-configured")
    KEY_REJECTED = (502, "llm-key-rejected")
    UNREACHABLE = (502, "llm-unreachable")
    UPSTREAM_ERROR = (502, "llm-error")
    BUSY = (503, "llm-busy")
    TIMEOUT = (504, "llm-timeout")

    def __init__(self, kind: tuple[int, str], message: str) -> None:
        super().__init__(kind[0], message, kind[1])


def _has_control_chars(value: str) -> bool:
    return any(ord(ch) < 0x20 or ord(ch) == 0x7F for ch in value)


def failure_for_status(status: int,
                       provider_label: str) -> Optional[ModelCatalogError]:
    """Map an upstream HTTP status to its plain-English failure."""
    if status == 200:
        return None
    if status in (401, 403):
        return ModelCatalogError(
            ModelCatalogError.KEY_REJECTED,
            f"{provider_label} rejected the API key — check that the "
            "configured key is correct and active, then try again.")
    if status == 400:
        return ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} rejected the model-list request as "
            "invalid (HTTP 400) — check the configured base URL points "
            "at the provider's API, then try again.")
    if status == 429:
        return ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} rate-limited the model list request — "
            "wait a moment and try again.")
    return ModelCatalogError(
        ModelCatalogError.UPSTREAM_ERROR,
        f"{provider_label} returned an error (HTTP {status}) while "
        "listing models — try again shortly.")


def _unreachable(provider_label: str, what: str) -> ModelCatalogError:
    return ModelCatalogError(
        ModelCatalogError.UNREACHABLE,
        f"{provider_label} {what} while listing models — check the "
        "network connection and the configured base URL, then retry.")


async def catalog_get(url: str, headers: dict[str, str],
                      timeout_seconds: float, provider_label: str,
                      transport=None) -> str:
    """GET ``url`` and return the body on HTTP 200, else raise."""
    if timeout_seconds <= 0:
        raise ModelCatalogError(
            ModelCatalogError.NOT_CONFIGURED,
            "The model-list timeout must be a positive number of "
            "seconds — check APISCOPE_LLM_MODELS_TIMEOUT_SECONDS.")
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise ModelCatalogError(
            ModelCatalogError.NOT_CONFIGURED,
            f"The configured {provider_label} base URL is not a valid "
            "URL — check APISCOPE_LLM_BASE_URL.")
    if parsed.username or parsed.password:
        raise ModelCatalogError(
            ModelCatalogError.NOT_CONFIGURED,
            f"The configured {provider_label} base URL must not "
            "contain a username or password — remove the credentials "
            "from the URL; the API key is sent in its header instead.")
    # A key-bearing catalogue call over http:// warns plainly.
    auth_value = next(
        (value for name, value in headers.items()
         if name.lower() in ("authorization", "x-goog-api-key")),
        None)
    warn_if_plain_http(url, provider_label, auth_value)
    # Validate header values first so a key with line breaks is
    # reported as a key problem, not misreported as a bad URL.
    for value in headers.values():
        if value is None or _has_control_chars(value):
            raise ModelCatalogError(
                ModelCatalogError.NOT_CONFIGURED,
                f"The configured {provider_label} API key contains line "
                "breaks or control characters — check the key value for "
                "stray whitespace and try again.")
    request_headers = {"Accept": "application/json", **headers}
    http = as_http_client(transport)
    try:
        # Overall deadline for the whole catalogue GET (semaphore
        # wait + slow-drip body), not just per-read timeouts.
        async with asyncio.timeout(max(0.001, float(timeout_seconds))):
            async with http.stream(
                    "GET", url, headers=request_headers,
                    timeout_seconds=timeout_seconds,
                    label=provider_label) as response:
                failure = failure_for_status(response.status_code,
                                             provider_label)
                if failure is not None:
                    raise failure
                body = bytearray()
                async for chunk in response.aiter_bytes():
                    body.extend(chunk)
                    if len(body) > MAX_RESPONSE_BYTES:
                        raise ModelCatalogError(
                            ModelCatalogError.UPSTREAM_ERROR,
                            f"{provider_label} returned a model list "
                            "that is too large to read safely — try "
                            "again shortly.")
                return bytes(body).decode("utf-8", errors="replace")
    except TimeoutError:
        raise ModelCatalogError(
            ModelCatalogError.TIMEOUT,
            f"{provider_label} timed out while listing models — "
            "check the network connection and the configured "
            "base URL, then retry.") from None
    except TransportError as error:
        if error.kind == "busy":
            raise ModelCatalogError(
                ModelCatalogError.BUSY,
                f"{provider_label} is busy with other requests — "
                "wait a moment and try listing models again."
            ) from None
        if error.kind == "timeout":
            raise ModelCatalogError(
                ModelCatalogError.TIMEOUT,
                f"{provider_label} timed out while listing models — "
                "check the network connection and the configured "
                "base URL, then retry.") from None
        if error.kind in ("too_large", "bad_encoding"):
            raise ModelCatalogError(
                ModelCatalogError.UPSTREAM_ERROR,
                f"{provider_label} returned a model list that is "
                "too large to read safely — try again shortly."
            ) from None
        raise _unreachable(provider_label,
                           "could not be reached") from None
