"""Endpoint documents as synced from the Java app.

Ingestion stays exactly as in Java: structured endpoint documents
(the ``toLlmReadableText()`` rendering) with metadata ``path``,
``httpMethod``, ``controller``, ``package``, ``method``,
``serviceName`` — no LLM enrichment, no re-chunking.
"""

from __future__ import annotations

import hashlib
import math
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


def canonical_metadata(metadata: dict) -> str:
    """Canonical metadata rendering for fingerprints/snapshot keys.

    Iterative (deeply nested metadata cannot exhaust the stack) and
    key-sorted, so equal metadata always renders identically.
    """
    return _canonical(metadata)


def _canonical(value) -> str:
    """Iterative canonical form (explicit stack of frames)."""
    out: list[str] = []
    # Frames: (value, state) — state None = enter, else closing text.
    stack: list[tuple] = [(value, None)]
    while stack:
        current, closing = stack.pop()
        if closing is not None:
            out.append(closing)
            continue
        if isinstance(current, dict):
            items = sorted(current.items(), key=lambda kv: str(kv[0]))
            out.append("{")
            stack.append((None, "}"))
            for key, item in reversed(items):
                stack.append((item, None))
                stack.append((None, f"{key!r}:"))
                stack.append((None, ","))
            if items:
                stack.pop()  # drop the first comma marker
        elif isinstance(current, (list, tuple)):
            out.append("[")
            stack.append((None, "]"))
            for item in reversed(current):
                stack.append((item, None))
                stack.append((None, ","))
            if current:
                stack.pop()
        elif isinstance(current, float):
            out.append(repr(current) if math.isfinite(current)
                       else "null")
        elif isinstance(current, (str, int, bool)) or current is None:
            out.append(repr(current))
        else:
            out.append(repr(str(current)))
    return "".join(out)


def fingerprint(documents: list["Document"]) -> str:
    """Fingerprint of the exact document set.

    Covers IDs, embedded text AND canonical metadata: a metadata-
    only change (path/method/controller/service) must not be
    skipped as "already indexed".
    """
    digest = hashlib.sha256()
    for document in sorted(documents, key=lambda d: d.id):
        for part in (document.id, document.hash,
                     document.metadata_key()):
            encoded = part.encode("utf-8")
            digest.update(str(len(encoded)).encode("ascii"))
            digest.update(b":")
            digest.update(encoded)
            digest.update(b"\n")
    return digest.hexdigest()


@dataclass(frozen=True)
class Document:
    id: str
    text: str
    metadata: dict[str, Any] = field(default_factory=dict)
    _hash_cache: Optional[str] = field(
        default=None, compare=False, repr=False)
    _metadata_key_cache: Optional[str] = field(
        default=None, compare=False, repr=False)

    @property
    def hash(self) -> str:
        """Text hash, computed once (documents are immutable)."""
        if self._hash_cache is None:
            object.__setattr__(self, "_hash_cache",
                               text_hash(self.text))
        return self._hash_cache

    def metadata_key(self) -> str:
        """Canonical metadata, computed once per document."""
        if self._metadata_key_cache is None:
            object.__setattr__(self, "_metadata_key_cache",
                               canonical_metadata(self.metadata))
        return self._metadata_key_cache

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
