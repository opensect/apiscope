"""Parsers for provider list-models payloads (Java parser ports).

Defensive by design: unknown fields are ignored, missing optional
fields become null/empty, entries without a usable id are skipped
rather than failing the whole list. Configured markers are applied
by the catalogue service, not here.
"""

from __future__ import annotations

import json
import math
from typing import Optional

from .catalog_http import ModelCatalogError

# Bounded catalogue parsing: model count per page/list and field
# lengths are capped so a hostile/broken upstream list cannot bloat
# memory or the API response. Oversize ids are skipped (unusable as
# a model name anyway); display text is truncated.
MAX_CATALOGUE_MODELS = 5000
MAX_MODELS_PER_PAGE = 1000
MAX_MODEL_ID_LENGTH = 200
MAX_DISPLAY_NAME_LENGTH = 200
MAX_DESCRIPTION_LENGTH = 1000
MAX_METHODS = 20
MAX_METHOD_LENGTH = 100
MAX_PAGE_TOKEN_LENGTH = 4096


def _capped_text(value: object, limit: int) -> Optional[str]:
    text = value if isinstance(value, str) else None
    return text[:limit] if text is not None else None


def _model(model_id: str, display_name: Optional[str],
           description: Optional[str], input_limit: Optional[int],
           output_limit: Optional[int], methods: list[str],
           chat: bool, embedding: bool) -> dict:
    return {
        "id": model_id,
        "displayName": display_name,
        "description": description,
        "inputTokenLimit": input_limit,
        "outputTokenLimit": output_limit,
        "supportedMethods": methods,
        "chat": chat,
        "embedding": embedding,
        "configuredChat": False,
        "configuredEmbedding": False,
    }


def _parse_json(body: str, provider_label: str) -> dict:
    """Parse a catalogue body; a malformed root is an upstream
    error, never silently an empty model list."""
    try:
        root = json.loads(body)
    except (ValueError, RecursionError):
        raise ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} returned an unreadable model list — "
            "try again shortly.") from None
    if not isinstance(root, dict):
        raise ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} returned an unreadable model list — "
            "try again shortly.")
    return root


def _entries(root: dict, field_name: str,
             provider_label: str) -> list:
    entries = root.get(field_name)
    if entries is None:
        return []
    if not isinstance(entries, list):
        raise ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} returned an unreadable model list — "
            "try again shortly.")
    return entries


def _text(value: object) -> Optional[str]:
    return value if isinstance(value, str) else None


_MAX_TOKEN_LIMIT = 10 ** 12


def _int(value: object) -> Optional[int]:
    """Token limit: finite, non-negative and sane, else None
    (a huge/NaN/Inf upstream number must not leak into the API)."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    if isinstance(value, float) and not math.isfinite(value):
        return None
    number = int(value)
    return number if 0 <= number <= _MAX_TOKEN_LIMIT else None


# Id fragments for models that are plainly not chat models.
_NON_CHAT_MARKERS = ("embed", "whisper", "transcri", "tts", "speech",
                     "dall-e", "moderation", "rerank", "image-gen",
                     "text-to-image")


def _guess_capability(model_id: str) -> tuple[bool, bool]:
    """(chat, embedding) guessed from the id where the provider
    reports no capability metadata. Conservative: known non-chat
    families are neither, embedding models are embedding-only."""
    lowered = model_id.lower()
    if "embed" in lowered:
        return False, True
    if any(marker in lowered for marker in _NON_CHAT_MARKERS):
        return False, False
    return True, False


def parse_gemini_page(body: str) -> tuple[list[dict], Optional[str]]:
    """One page of Gemini ``GET /v1beta/models`` + next page token.

    Capability from ``supportedGenerationMethods``:
    generateContent/generateMessage → chat, embedContent → embedding.
    The ``models/`` resource prefix is stripped from ids.
    """
    root = _parse_json(body, "Gemini")
    models: list[dict] = []
    entries = _entries(root, "models", "Gemini")
    for entry in entries[:MAX_MODELS_PER_PAGE]:
        if not isinstance(entry, dict):
            continue
        name = _text(entry.get("name"))
        if not name or not name.strip():
            continue
        model_id = name[len("models/"):] \
            if name.startswith("models/") else name
        model_id = model_id.strip()
        if not model_id or len(model_id) > MAX_MODEL_ID_LENGTH:
            continue
        methods = [m[:MAX_METHOD_LENGTH]
                   for m in entry.get("supportedGenerationMethods")
                   or [] if isinstance(m, str) and m.strip()] \
            [:MAX_METHODS] \
            if isinstance(entry.get("supportedGenerationMethods"),
                          list) else []
        display = _capped_text(entry.get("displayName"),
                               MAX_DISPLAY_NAME_LENGTH)
        if methods:
            chat = ("generateContent" in methods
                    or "generateMessage" in methods)
            embedding = "embedContent" in methods
        else:
            chat, embedding = _guess_capability(model_id)
        models.append(_model(
            model_id,
            display if display and display.strip() else model_id,
            _capped_text(entry.get("description"),
                         MAX_DESCRIPTION_LENGTH),
            _int(entry.get("inputTokenLimit")),
            _int(entry.get("outputTokenLimit")),
            methods, chat, embedding))
    token = _text(root.get("nextPageToken"))
    if token and len(token) > MAX_PAGE_TOKEN_LENGTH:
        raise ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            "Gemini returned an unreadable model list — "
            "try again shortly.")
    return models, token if token and token.strip() else None


def parse_ollama(body: str) -> list[dict]:
    """Ollama ``GET /api/tags``; capability inferred from the name."""
    root = _parse_json(body, "Ollama")
    models: list[dict] = []
    entries = _entries(root, "models", "Ollama")
    for entry in entries[:MAX_MODELS_PER_PAGE]:
        if not isinstance(entry, dict):
            continue
        name = _text(entry.get("name"))
        if not name or not name.strip():
            continue
        model_id = name.strip()
        if len(model_id) > MAX_MODEL_ID_LENGTH:
            continue
        chat, embedding = _guess_capability(model_id)
        models.append(_model(
            model_id, model_id, _describe_ollama(entry.get("details")),
            None, None, [], chat, embedding))
    return models


def _describe_ollama(details: object) -> Optional[str]:
    if not isinstance(details, dict):
        return None
    parts = []
    for field_name in ("family", "parameter_size", "quantization_level"):
        value = _capped_text(details.get(field_name),
                             MAX_DISPLAY_NAME_LENGTH)
        if value and value.strip():
            parts.append(value)
    return " · ".join(parts)[:MAX_DESCRIPTION_LENGTH] \
        if parts else None


def parse_openai_compatible(body: str, provider_label: str) -> list[dict]:
    """OpenAI-compatible ``GET {base}/models`` (``data[].id`` only).

    No display names/descriptions/token limits are invented; capability
    is inferred conservatively from the id (``embed`` → embedding).
    """
    root = _parse_json(body, provider_label)
    models: list[dict] = []
    entries = _entries(root, "data", provider_label)
    for entry in entries[:MAX_MODELS_PER_PAGE]:
        if not isinstance(entry, dict):
            continue
        raw_id = _text(entry.get("id"))
        if not raw_id or not raw_id.strip():
            continue
        model_id = raw_id.strip()
        if len(model_id) > MAX_MODEL_ID_LENGTH:
            continue
        chat, embedding = _guess_capability(model_id)
        models.append(_model(model_id, model_id, None, None, None,
                             [], chat, embedding))
    return models
