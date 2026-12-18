"""File persistence for the vector index, with marker + quarantine.

Port of Java ``VectorStoreConfig`` / ``VectorStoreMarker``:

- The store is one JSON file; a sidecar marker (``<path>.meta``)
  records the document fingerprint, the embedding identity that
  produced the vectors, and the ingested document IDs. The marker —
  not the mere existence of the store file — proves the store holds
  valid, complete data.
- A store with no readable marker, a marker naming a different
  embedding provider/model, or a corrupt store file is quarantined
  (renamed aside with its marker deleted) instead of trusted; the
  retained documents are then re-embedded from scratch.
- Writes go through a temp file + atomic move so a crash mid-write
  cannot leave a half-written file claiming to be valid.
"""

from __future__ import annotations

import json
import logging
import os
import tempfile
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Optional

from .documents import Document, IndexedDocument, text_hash

log = logging.getLogger("apiscope_ai.index")

STORE_VERSION = 1
_FINGERPRINT_PREFIX = "fingerprint="
_EMBEDDING_PREFIX = "embedding="


@dataclass(frozen=True)
class Marker:
    fingerprint: str
    embedding_identity: Optional[str]
    document_ids: frozenset


@dataclass(frozen=True)
class LoadedStore:
    """Startup load outcome.

    ``trusted`` documents carry vectors that match the current
    embedding identity; ``retained`` documents need re-embedding
    (identity changed / marker missing) but their text is kept so the
    index can rebuild without waiting for the Java app to re-sync.
    """

    trusted: list[IndexedDocument]
    retained: list[Document]
    fingerprint: Optional[str]


class VectorStoreFile:
    def __init__(self, path: str) -> None:
        self._path = Path(path)

    @property
    def path(self) -> Path:
        return self._path

    @property
    def marker_path(self) -> Path:
        return Path(str(self._path) + ".meta")

    # -- marker -----------------------------------------------------------

    def read_marker(self) -> Optional[Marker]:
        marker_file = self.marker_path
        if not marker_file.is_file():
            return None
        try:
            lines = marker_file.read_text(encoding="utf-8").splitlines()
        except OSError:
            log.warning("Could not read vector store marker")
            return None
        fingerprint: Optional[str] = None
        identity: Optional[str] = None
        ids: set[str] = set()
        for line in lines:
            trimmed = line.strip()
            if not trimmed:
                continue
            if trimmed.startswith(_FINGERPRINT_PREFIX):
                fingerprint = trimmed[len(_FINGERPRINT_PREFIX):].strip()
            elif trimmed.startswith(_EMBEDDING_PREFIX):
                identity = trimmed[len(_EMBEDDING_PREFIX):].strip()
            else:
                ids.add(trimmed)
        if not fingerprint:
            log.warning("Ignoring incomplete vector store marker")
            return None
        return Marker(fingerprint=fingerprint,
                      embedding_identity=identity or None,
                      document_ids=frozenset(ids))

    def write_marker(self, fingerprint_value: str,
                     embedding_identity: str,
                     document_ids) -> None:
        lines = [f"{_FINGERPRINT_PREFIX}{fingerprint_value}",
                 f"{_EMBEDDING_PREFIX}{embedding_identity}"]
        lines.extend(sorted(document_ids))
        self._atomic_write(self.marker_path,
                          ("\n".join(lines) + "\n").encode("utf-8"))

    def delete_marker(self) -> None:
        try:
            self.marker_path.unlink(missing_ok=True)
        except OSError:
            log.warning("Could not delete vector store marker")

    # -- store file ---------------------------------------------------------

    def save(self, indexed: list[IndexedDocument]) -> None:
        payload = {
            "version": STORE_VERSION,
            "documents": [
                {
                    "id": item.document.id,
                    "text": item.document.text,
                    "metadata": item.document.metadata,
                    "textHash": item.document.hash,
                    "vector": list(item.vector),
                }
                for item in indexed
            ],
        }
        self._atomic_write(
            self._path,
            json.dumps(payload, ensure_ascii=False).encode("utf-8"))

    def load(self, current_identity: str) -> LoadedStore:
        """Load at startup, quarantining anything untrusted."""
        if not self._path.is_file():
            return LoadedStore(trusted=[], retained=[], fingerprint=None)
        try:
            indexed = self._read_store()
        except (OSError, ValueError, KeyError, TypeError):
            log.warning("Vector store is corrupt or unreadable — "
                        "quarantining it and starting empty")
            self._quarantine()
            return LoadedStore(trusted=[], retained=[], fingerprint=None)
        marker = self.read_marker()
        if marker is None or marker.embedding_identity != current_identity:
            log.warning(
                "Vector store has no usable marker for the current "
                "embedding provider/model — quarantining it and "
                "re-embedding the retained documents")
            retained = [item.document for item in indexed]
            self._quarantine()
            return LoadedStore(trusted=[], retained=retained,
                               fingerprint=None)
        return LoadedStore(trusted=indexed, retained=[],
                           fingerprint=marker.fingerprint)

    def _read_store(self) -> list[IndexedDocument]:
        raw = json.loads(self._path.read_text(encoding="utf-8"))
        if not isinstance(raw, dict) or raw.get("version") != STORE_VERSION:
            raise ValueError("unknown vector store format")
        entries = raw.get("documents")
        if not isinstance(entries, list):
            raise ValueError("vector store has no documents list")
        indexed: list[IndexedDocument] = []
        for entry in entries:
            if not isinstance(entry, dict):
                raise ValueError("vector store entry is not an object")
            document_id = entry["id"]
            text = entry["text"]
            metadata = entry.get("metadata") or {}
            vector = entry["vector"]
            if not isinstance(document_id, str) \
                    or not isinstance(text, str) \
                    or not isinstance(metadata, dict) \
                    or not isinstance(vector, list) or not vector \
                    or entry.get("textHash") != text_hash(text):
                raise ValueError("vector store entry is invalid")
            floats = []
            for value in vector:
                if isinstance(value, bool) \
                        or not isinstance(value, (int, float)):
                    raise ValueError("vector store vector is invalid")
                floats.append(float(value))
            indexed.append(IndexedDocument(
                document=Document(id=document_id, text=text,
                                  metadata=dict(metadata)),
                vector=tuple(floats)))
        return indexed

    def _quarantine(self) -> None:
        """Move an untrusted store aside (or delete it) with its marker."""
        self.delete_marker()
        timestamp = datetime.now().strftime("%Y%m%d%H%M%S")
        target = self._path.with_name(
            f"{self._path.name}.quarantined-{timestamp}")
        try:
            os.replace(self._path, target)
            log.warning("Quarantined vector store file")
        except OSError:
            try:
                self._path.unlink(missing_ok=True)
                log.warning("Deleted unusable vector store file")
            except OSError:
                log.error("Could not quarantine or delete the vector "
                          "store file — please remove it manually")

    def _atomic_write(self, target: Path, content: bytes) -> None:
        parent = target.absolute().parent
        parent.mkdir(parents=True, exist_ok=True)
        fd, temp_name = tempfile.mkstemp(dir=str(parent),
                                         prefix=target.name + ".",
                                         suffix=".tmp")
        try:
            with os.fdopen(fd, "wb") as handle:
                handle.write(content)
            os.replace(temp_name, target)
        finally:
            try:
                os.unlink(temp_name)
            except OSError:
                pass
