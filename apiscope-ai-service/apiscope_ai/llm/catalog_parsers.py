"""Parsers for provider list-models payloads (Java parser ports).

Defensive by design: unknown fields are ignored, missing optional
fields become null/empty, entries without a usable id are skipped
rather than failing the whole list. Configured markers are applied
by the catalogue service, not here.
"""

from __future__ import annotations

import json
from typing import Optional

from .catalog_http import ModelCatalogError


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
    try:
        root = json.loads(body)
    except ValueError:
        raise ModelCatalogError(
            ModelCatalogError.UPSTREAM_ERROR,
            f"{provider_label} returned an unreadable model list — "
            "try again shortly.") from None
    return root if isinstance(root, dict) else {}


def _text(value: object) -> Optional[str]:
    return value if isinstance(value, str) else None


def _int(value: object) -> Optional[int]:
    if isinstance(value, bool):
        return None
    return int(value) if isinstance(value, (int, float)) else None


def parse_gemini_page(body: str) -> tuple[list[dict], Optional[str]]:
    """One page of Gemini ``GET /v1beta/models`` + next page token.

    Capability from ``supportedGenerationMethods``:
    generateContent/generateMessage → chat, embedContent → embedding.
    The ``models/`` resource prefix is stripped from ids.
    """
    root = _parse_json(body, "Gemini")
    models: list[dict] = []
    entries = root.get("models")
    if isinstance(entries, list):
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            name = _text(entry.get("name"))
            if not name or not name.strip():
                continue
            model_id = name[len("models/"):] \
                if name.startswith("models/") else name
            if not model_id.strip():
                continue
            methods = [m for m in entry.get("supportedGenerationMethods")
                       or [] if isinstance(m, str) and m.strip()] \
                if isinstance(entry.get("supportedGenerationMethods"),
                              list) else []
            display = _text(entry.get("displayName"))
            models.append(_model(
                model_id,
                display if display and display.strip() else model_id,
                _text(entry.get("description")),
                _int(entry.get("inputTokenLimit")),
                _int(entry.get("outputTokenLimit")),
                methods,
                "generateContent" in methods
                or "generateMessage" in methods,
                "embedContent" in methods))
    token = _text(root.get("nextPageToken"))
    return models, token if token and token.strip() else None


def parse_ollama(body: str) -> list[dict]:
    """Ollama ``GET /api/tags``; capability inferred from the name."""
    root = _parse_json(body, "Ollama")
    models: list[dict] = []
    entries = root.get("models")
    if isinstance(entries, list):
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            name = _text(entry.get("name"))
            if not name or not name.strip():
                continue
            model_id = name.strip()
            embedding = "embed" in model_id.lower()
            models.append(_model(
                model_id, model_id, _describe_ollama(entry.get("details")),
                None, None, [], not embedding, embedding))
    return models


def _describe_ollama(details: object) -> Optional[str]:
    if not isinstance(details, dict):
        return None
    parts = []
    for field_name in ("family", "parameter_size", "quantization_level"):
        value = _text(details.get(field_name))
        if value and value.strip():
            parts.append(value)
    return " · ".join(parts) if parts else None


def parse_openai_compatible(body: str, provider_label: str) -> list[dict]:
    """OpenAI-compatible ``GET {base}/models`` (``data[].id`` only).

    No display names/descriptions/token limits are invented; capability
    is inferred conservatively from the id (``embed`` → embedding).
    """
    root = _parse_json(body, provider_label)
    models: list[dict] = []
    entries = root.get("data")
    if isinstance(entries, list):
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            raw_id = _text(entry.get("id"))
            if not raw_id or not raw_id.strip():
                continue
            model_id = raw_id.strip()
            embedding = "embed" in model_id.lower()
            models.append(_model(model_id, model_id, None, None, None,
                                 [], not embedding, embedding))
    return models
