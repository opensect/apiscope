"""Request schemas for the internal API (manual validation).

Plain dataclasses + explicit parsers — no pydantic. Validation
limits mirror the Java contracts (chat question/history, mock-data
caps, model-listing key/provider caps) and messages match the old
pydantic wording where the UI may display them. Every failure is a
400 ``{error, kind:"validation"}`` and never echoes submitted
values — keys in particular. Unknown fields are ignored, as before.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, Optional

from ..errors import validation_error

MAX_DOCUMENTS = 10000
MAX_DOCUMENT_TEXT = 100000


@dataclass(frozen=True)
class HistoryMessage:
    role: str
    content: str


@dataclass(frozen=True)
class ChatRequest:
    question: str
    history: list[HistoryMessage] = field(default_factory=list)


@dataclass(frozen=True)
class DocumentIn:
    id: str
    text: str
    metadata: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class DocumentsSyncRequest:
    documents: list[DocumentIn]
    fingerprint: Optional[str] = None
    force: bool = False


@dataclass(frozen=True)
class MockDataRequest:
    endpoint: dict[str, Any]


@dataclass(frozen=True)
class ModelsRequest:
    provider: Optional[str] = None
    api_key: Optional[str] = field(default=None, repr=False)


@dataclass(frozen=True)
class ApplyConfigRequest:
    provider: Optional[str] = None
    model: Optional[str] = None
    api_key: Optional[str] = field(default=None, repr=False)


class _Errors:
    """Collect field errors, then raise one validation ApiError."""

    def __init__(self) -> None:
        self.messages: list[str] = []

    def add(self, location: str, message: str) -> None:
        self.messages.append(
            f"{location}: {message}" if location else message)

    def raise_if_any(self) -> None:
        if self.messages:
            raise validation_error("; ".join(self.messages))


def parse_json_body(body: bytes, *, optional: bool = False) -> Any:
    """Decode a JSON body; empty means None only for optional bodies."""
    if not body or not body.strip():
        if optional:
            return None
        raise validation_error("Field required")
    try:
        return json.loads(body)
    except (ValueError, UnicodeDecodeError, RecursionError):
        raise validation_error("JSON decode error") from None


def _require_object(value: Any, errors: _Errors) -> dict:
    if value is None:
        errors.add("", "Field required")
        return {}
    if not isinstance(value, dict):
        errors.add("", "Input should be a valid dictionary")
        return {}
    return value


def _string(obj: dict, name: str, errors: _Errors, *,
            required: bool = True, location: Optional[str] = None
            ) -> Optional[str]:
    loc = location if location is not None else name
    if name not in obj:
        if required:
            errors.add(loc, "Field required")
        return None
    value = obj[name]
    if not isinstance(value, str):
        if value is not None or required:
            errors.add(loc, "Input should be a valid string")
        return None
    return value


def _bool(obj: dict, name: str, errors: _Errors,
          default: bool = False) -> bool:
    if name not in obj or obj[name] is None:
        return default
    value = obj[name]
    if isinstance(value, bool):
        return value
    if isinstance(value, int) and value in (0, 1):
        return bool(value)
    if isinstance(value, str) and value.strip().lower() in (
            "true", "false", "1", "0", "yes", "no", "on", "off"):
        return value.strip().lower() in ("true", "1", "yes", "on")
    errors.add(name, "Input should be a valid boolean")
    return default


def parse_chat_request(value: Any) -> ChatRequest:
    errors = _Errors()
    obj = _require_object(value, errors)
    question = _string(obj, "question", errors)
    if question is not None:
        if not question.strip():
            errors.add("question", "Question must not be blank")
        elif len(question) > 2000:
            errors.add("question",
                       "Question must not exceed 2000 characters")
    history: list[HistoryMessage] = []
    raw_history = obj.get("history", [])
    if not isinstance(raw_history, list):
        errors.add("history", "Input should be a valid list")
        raw_history = []
    if len(raw_history) > 10:
        errors.add("history", "History must not exceed 10 messages")
    for index, item in enumerate(raw_history):
        loc = f"history.{index}"
        if not isinstance(item, dict):
            errors.add(loc, "Input should be a valid dictionary")
            continue
        role = _string(item, "role", errors, location=f"{loc}.role")
        content = _string(item, "content", errors,
                          location=f"{loc}.content")
        if role is not None and role not in ("user", "assistant"):
            errors.add(f"{loc}.role", "Role must be user or assistant")
        if content is not None:
            if not content.strip():
                errors.add(f"{loc}.content",
                           "History content must not be blank")
            elif len(content) > 2000:
                errors.add(f"{loc}.content",
                           "History content must not exceed "
                           "2000 characters")
        if role is not None and content is not None:
            history.append(HistoryMessage(role=role, content=content))
    errors.raise_if_any()
    return ChatRequest(question=question or "", history=history)


def parse_documents_sync(value: Any) -> DocumentsSyncRequest:
    errors = _Errors()
    obj = _require_object(value, errors)
    documents: list[DocumentIn] = []
    if "documents" not in obj:
        errors.add("documents", "Field required")
        raw_documents: list = []
    elif not isinstance(obj["documents"], list):
        errors.add("documents", "Input should be a valid list")
        raw_documents = []
    else:
        raw_documents = obj["documents"]
    if len(raw_documents) > MAX_DOCUMENTS:
        errors.add("documents", "Too many documents in one sync")
    for index, item in enumerate(raw_documents):
        loc = f"documents.{index}"
        if not isinstance(item, dict):
            errors.add(loc, "Input should be a valid dictionary")
            continue
        doc_id = _string(item, "id", errors, location=f"{loc}.id")
        text = _string(item, "text", errors, location=f"{loc}.text")
        metadata = item.get("metadata", {})
        if not isinstance(metadata, dict):
            errors.add(f"{loc}.metadata",
                       "Input should be a valid dictionary")
            metadata = {}
        if doc_id is not None:
            if not doc_id.strip():
                errors.add(f"{loc}.id", "Document id must not be blank")
            elif len(doc_id) > 500:
                errors.add(f"{loc}.id", "Document id is too long")
        if text is not None and len(text) > MAX_DOCUMENT_TEXT:
            errors.add(f"{loc}.text", "Document text is too long")
        if doc_id is not None and text is not None:
            documents.append(DocumentIn(id=doc_id, text=text,
                                        metadata=dict(metadata)))
    fingerprint = _string(obj, "fingerprint", errors, required=False)
    force = _bool(obj, "force", errors, default=False)
    errors.raise_if_any()
    return DocumentsSyncRequest(documents=documents,
                                fingerprint=fingerprint, force=force)


def parse_mock_data_request(value: Any) -> MockDataRequest:
    errors = _Errors()
    obj = _require_object(value, errors)
    if "endpoint" not in obj:
        errors.add("endpoint", "Field required")
        endpoint: dict = {}
    elif not isinstance(obj["endpoint"], dict):
        errors.add("endpoint", "Input should be a valid dictionary")
        endpoint = {}
    else:
        endpoint = obj["endpoint"]
    errors.raise_if_any()
    return MockDataRequest(endpoint=endpoint)


def parse_models_request(value: Any) -> Optional[ModelsRequest]:
    if value is None:
        return None
    errors = _Errors()
    obj = _require_object(value, errors)
    provider = _string(obj, "provider", errors, required=False)
    api_key = _string(obj, "apiKey", errors, required=False)
    errors.raise_if_any()
    return ModelsRequest(provider=provider, api_key=api_key)


def parse_apply_config_request(
        value: Any) -> Optional[ApplyConfigRequest]:
    if value is None:
        return None
    errors = _Errors()
    obj = _require_object(value, errors)
    provider = _string(obj, "provider", errors, required=False)
    model = _string(obj, "model", errors, required=False)
    api_key = _string(obj, "apiKey", errors, required=False)
    errors.raise_if_any()
    return ApplyConfigRequest(provider=provider, model=model,
                              api_key=api_key)
