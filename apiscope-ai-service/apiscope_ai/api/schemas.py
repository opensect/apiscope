"""Request schemas for the internal API.

Validation limits mirror the Java contracts (chat question/history,
mock-data caps, model-listing key/provider caps). Validation errors
answer ``{error, kind:"validation"}`` with plain-English messages
that never echo submitted values — keys in particular.
"""

from __future__ import annotations

from typing import Any, Optional

from pydantic import BaseModel, Field, field_validator

MAX_DOCUMENTS = 10000
MAX_DOCUMENT_TEXT = 100000


class HistoryMessage(BaseModel):
    role: str
    content: str

    @field_validator("role")
    @classmethod
    def _role(cls, value: str) -> str:
        if value not in ("user", "assistant"):
            raise ValueError("Role must be user or assistant")
        return value

    @field_validator("content")
    @classmethod
    def _content(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("History content must not be blank")
        if len(value) > 2000:
            raise ValueError(
                "History content must not exceed 2000 characters")
        return value


class ChatRequest(BaseModel):
    question: str
    history: list[HistoryMessage] = Field(default_factory=list)

    @field_validator("question")
    @classmethod
    def _question(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Question must not be blank")
        if len(value) > 2000:
            raise ValueError("Question must not exceed 2000 characters")
        return value

    @field_validator("history")
    @classmethod
    def _history(cls, value: list) -> list:
        if len(value) > 10:
            raise ValueError("History must not exceed 10 messages")
        return value


class DocumentIn(BaseModel):
    id: str
    text: str
    metadata: dict[str, Any] = Field(default_factory=dict)

    @field_validator("id")
    @classmethod
    def _id(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Document id must not be blank")
        if len(value) > 500:
            raise ValueError("Document id is too long")
        return value

    @field_validator("text")
    @classmethod
    def _text(cls, value: str) -> str:
        if len(value) > MAX_DOCUMENT_TEXT:
            raise ValueError("Document text is too long")
        return value


class DocumentsSyncRequest(BaseModel):
    documents: list[DocumentIn]
    fingerprint: Optional[str] = None
    force: bool = False

    @field_validator("documents")
    @classmethod
    def _documents(cls, value: list) -> list:
        if len(value) > MAX_DOCUMENTS:
            raise ValueError("Too many documents in one sync")
        return value


class MockDataRequest(BaseModel):
    endpoint: dict[str, Any]


class ModelsRequest(BaseModel):
    provider: Optional[str] = None
    apiKey: Optional[str] = Field(default=None, repr=False)

    def __repr__(self) -> str:  # never echo the entered key
        return (f"ModelsRequest(provider={self.provider!r}, "
                f"apiKey={'***' if self.apiKey else None})")


class ApplyConfigRequest(BaseModel):
    provider: Optional[str] = None
    model: Optional[str] = None
    apiKey: Optional[str] = Field(default=None, repr=False)

    def __repr__(self) -> str:
        return (f"ApplyConfigRequest(provider={self.provider!r}, "
                f"model={self.model!r}, "
                f"apiKey={'***' if self.apiKey else None})")
