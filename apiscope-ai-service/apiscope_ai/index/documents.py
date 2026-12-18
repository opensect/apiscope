"""Endpoint documents as synced from the Java app.

Ingestion stays exactly as in Java: structured endpoint documents
(the ``toLlmReadableText()`` rendering) with metadata ``path``,
``httpMethod``, ``controller``, ``package``, ``method``,
``serviceName`` — no LLM enrichment, no re-chunking.
"""

from __future__ import annotations

import hashlib
from dataclasses import dataclass, field
from typing import Any, Optional


def display_service(service_name: Optional[str]) -> str:
    """Trimmed service name, or ``local`` when blank (Java ServiceNames)."""
    return service_name.strip() if service_name and service_name.strip() \
        else "local"


def normalised_service(service_name: Optional[str]) -> str:
    return display_service(service_name).lower()


def text_hash(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def fingerprint(documents: list["Document"]) -> str:
    """Fingerprint of the exact document set (IDs + embedded text)."""
    digest = hashlib.sha256()
    for document in sorted(documents, key=lambda d: d.id):
        digest.update(document.id.encode("utf-8"))
        digest.update(b"\n")
        digest.update(document.text.encode("utf-8"))
        digest.update(b"\n")
    return digest.hexdigest()


@dataclass(frozen=True)
class Document:
    id: str
    text: str
    metadata: dict[str, Any] = field(default_factory=dict)

    @property
    def hash(self) -> str:
        return text_hash(self.text)

    @property
    def path(self) -> Optional[str]:
        value = self.metadata.get("path")
        return value if isinstance(value, str) else None

    @property
    def http_method(self) -> Optional[str]:
        value = self.metadata.get("httpMethod")
        return value if isinstance(value, str) else None

    @property
    def controller(self) -> Optional[str]:
        value = self.metadata.get("controller")
        return value if isinstance(value, str) else None

    @property
    def service_name(self) -> str:
        value = self.metadata.get("serviceName")
        return display_service(value if isinstance(value, str) else None)

    def identity_key(self) -> str:
        """Service+method+path identity used for dedupe/reranking."""
        method = (self.http_method or "").upper()
        return f"{normalised_service(self.service_name)}|{method} {self.path}"


@dataclass(frozen=True)
class IndexedDocument:
    document: Document
    vector: tuple[float, ...]
