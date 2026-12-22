"""SQLite + sqlite-vec vector store (single DB file, WAL).

Replaces the old custom JSON store. Schema:

- ``documents`` — id, text, metadata JSON (service identity etc.),
  text hash. Retained documents survive an embedding-identity
  change so they can be re-embedded without a Java re-sync.
- ``vec_documents`` — sqlite-vec ``vec0`` virtual table, cosine
  distance, rowid = ``documents.doc_pk``. Recreated when the
  embedding dimension changes.
- ``meta`` — schema version, embedding identity
  (``provider|model``), embedding dimension, document fingerprint.

Sync is one transaction: delete missing, upsert changed, update the
marker — a crash cannot leave a half-synced set claiming to be
valid. Only a corruption-class failure (corrupt / not-a-database /
integrity-check failure) quarantines the DB file (renamed aside
with its WAL sidecars) and starts fresh; the Java app's
reconciliation re-syncs. Locked / read-only / IO errors fail loud
and keep the file untouched — quarantining a healthy DB because it
was briefly locked would destroy the index. DB files are chmod
0600 (a newly created DB directory 0700) where POSIX allows, and
quarantine retention is capped by count and total bytes. The sqlite-vec extension is loaded from
the installed ``sqlite-vec`` wheel without importing its Python
package (which probes for numpy); ``serialize_float32`` is just
``struct.pack``.
"""

from __future__ import annotations

import json
import logging
import os
import sqlite3
import math
import struct
import threading
import uuid
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Optional, Protocol

from .documents import Document, IndexedDocument, text_hash

log = logging.getLogger("apiscope_ai.index")

SCHEMA_VERSION = "1"

DEFAULT_QUARANTINE_MAX_BYTES = 64 * 1024 * 1024

# SQLite primary result codes that mean the file itself is corrupt:
# SQLITE_CORRUPT (11) and SQLITE_NOTADB (26). Everything else
# (locked/busy 5/6, readonly 8, IO 10, cantopen 14, full 13, ...)
# is an environment problem: fail loud, keep the file.
_CORRUPTION_CODES = frozenset({11, 26})
_CORRUPTION_MARKERS = (
    "integrity_check failed",
    "unknown schema version",
    "document hash mismatch",
    "document metadata unreadable",
    "document metadata is not an object",
    "embedding dimension marker unreadable",
    "stored vector missing or invalid",
    "file is not a database",
    "database disk image is malformed",
    "database schema is corrupt",
    "malformed database schema",
)


def _is_corruption(error: sqlite3.Error) -> bool:
    code = getattr(error, "sqlite_errorcode", None)
    if isinstance(code, int) and (code & 0xFF) in _CORRUPTION_CODES:
        return True
    message = str(error).lower()
    return any(marker in message for marker in _CORRUPTION_MARKERS)


def _chmod_private(path: Path, mode: int) -> None:
    """Best-effort POSIX permission tightening (no-op elsewhere)."""
    if os.name != "posix":
        return
    try:
        os.chmod(path, mode)
    except OSError:
        log.debug("Could not tighten permissions on a vector DB file")


class StoreError(Exception):
    """The vector store cannot be used (plain-English message)."""


@dataclass(frozen=True)
class LoadedStore:
    """Startup load outcome.

    ``trusted`` documents carry vectors matching the current
    embedding identity; ``retained`` documents need re-embedding
    (identity/dimension changed) but their text is kept.
    ``recovered`` is True when a corrupt DB was quarantined.
    """

    trusted: list[IndexedDocument]
    retained: list[Document]
    fingerprint: Optional[str]
    recovered: bool = False


class VectorStorePort(Protocol):
    """Narrow store interface the index service depends on."""

    def load(self, current_identity: str) -> LoadedStore: ...

    def sync(self, indexed: list[IndexedDocument],
             changed_ids: set[str], fingerprint: str,
             identity: str) -> None: ...

    def query(self, vector: list[float],
              limit: int) -> Optional[list[tuple[str, float]]]: ...

    def close(self) -> None: ...


def _extension_path() -> str:
    """Path of the vec0 loadable extension inside the sqlite-vec wheel."""
    import importlib.util

    spec = importlib.util.find_spec("sqlite_vec")
    if spec is not None and spec.submodule_search_locations:
        candidate = Path(spec.submodule_search_locations[0]) / "vec0"
        if candidate.with_suffix(".so").is_file() or \
                candidate.with_suffix(".dylib").is_file() or \
                candidate.with_suffix(".dll").is_file():
            return str(candidate)
    import sqlite_vec  # fallback: the package's own helper

    return sqlite_vec.loadable_path()


def _serialize(vector) -> bytes:
    return struct.pack(f"{len(vector)}f", *vector)


def _deserialize(blob: bytes) -> tuple[float, ...]:
    count = len(blob) // 4
    return struct.unpack(f"{count}f", blob[: count * 4])


def _valid_vector(vector) -> bool:
    return bool(vector) and len(vector) <= 16384 and all(
        isinstance(v, (int, float)) and not isinstance(v, bool)
        and math.isfinite(v) for v in vector) and any(
        v != 0 for v in vector)


def _metadata_json(metadata: dict) -> str:
    try:
        return json.dumps(metadata, ensure_ascii=False)
    except (TypeError, ValueError, RecursionError):
        raise StoreError(
            "Document metadata could not be saved, so the vector "
            "database was not updated.") from None


class SqliteVecStore:
    """One SQLite DB file; one connection guarded by a lock.

    Embedded mode is single-process: WAL + busy_timeout tolerate a
    second connection briefly, but two service processes must not
    share one DB file.
    """

    def __init__(self, path: str,
                 quarantine_retention: int = 5,
                 quarantine_max_bytes: int =
                 DEFAULT_QUARANTINE_MAX_BYTES) -> None:
        self._path = Path(path)
        self._quarantine_retention = max(1, quarantine_retention)
        self._quarantine_max_bytes = max(0, quarantine_max_bytes)
        self._lock = threading.Lock()
        self._conn: Optional[sqlite3.Connection] = None
        self._dimension: Optional[int] = None
        self._closed = False

    @property
    def path(self) -> Path:
        return self._path

    def _chmod_files(self) -> None:
        for suffix in ("", "-wal", "-shm"):
            candidate = Path(str(self._path) + suffix)
            if candidate.is_file():
                _chmod_private(candidate, 0o600)

    # -- connection ------------------------------------------------------

    def _connect(self) -> sqlite3.Connection:
        if self._conn is not None:
            return self._conn
        parent_existed = self._path.parent.exists()
        try:
            self._path.parent.mkdir(parents=True, exist_ok=True)
        except OSError:
            raise StoreError(
                "The vector database directory could not be created. "
                "Check that APISCOPE_SQLITE_VEC_PATH points at a "
                "writable location, then reindex.") from None
        if not parent_existed:
            # Only a directory we created is tightened; an existing
            # parent (e.g. the working directory) is never chmodded.
            _chmod_private(self._path.parent, 0o700)
        conn = sqlite3.connect(str(self._path), check_same_thread=False,
                               timeout=5.0)
        self._chmod_files()
        try:
            conn.enable_load_extension(True)
            try:
                conn.load_extension(_extension_path())
            except Exception:
                # A missing/broken sqlite-vec extension is an
                # install problem, not DB corruption: never
                # quarantine a healthy DB for it.
                conn.close()
                raise StoreError(
                    "The sqlite-vec extension could not be loaded. "
                    "Reinstall the AI service dependencies, then "
                    "reindex.") from None
            finally:
                try:
                    conn.enable_load_extension(False)
                except sqlite3.Error:
                    pass
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("PRAGMA synchronous=NORMAL")
            conn.execute("PRAGMA busy_timeout=5000")
            conn.execute("PRAGMA foreign_keys=ON")
            self._create_schema(conn)
            self._chmod_files()  # WAL sidecars exist by now
        except StoreError:
            raise
        except sqlite3.Error:
            conn.close()
            raise
        self._conn = conn
        self._closed = False
        return conn

    @staticmethod
    def _create_schema(conn: sqlite3.Connection) -> None:
        conn.execute(
            "CREATE TABLE IF NOT EXISTS meta ("
            " key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        conn.execute(
            "CREATE TABLE IF NOT EXISTS documents ("
            " doc_pk INTEGER PRIMARY KEY,"
            " id TEXT NOT NULL UNIQUE,"
            " text TEXT NOT NULL,"
            " metadata_json TEXT NOT NULL,"
            " text_hash TEXT NOT NULL)")
        conn.commit()

    def _meta(self, conn: sqlite3.Connection) -> dict[str, str]:
        return {key: value for key, value in
                conn.execute("SELECT key, value FROM meta")}

    def _vec_dimension(self, conn: sqlite3.Connection) -> Optional[int]:
        row = conn.execute(
            "SELECT sql FROM sqlite_master WHERE type='table'"
            " AND name='vec_documents'").fetchone()
        if row is None or not row[0]:
            return None
        # CREATE VIRTUAL TABLE vec_documents USING vec0(
        #   embedding float[N] distance_metric=cosine)
        sql = row[0]
        start = sql.find("float[")
        if start < 0:
            return None
        end = sql.find("]", start)
        try:
            return int(sql[start + len("float["):end])
        except ValueError:
            return None

    # -- load --------------------------------------------------------------

    def load(self, current_identity: str) -> LoadedStore:
        with self._lock:
            self._closed = False  # explicit lifecycle reopen
            try:
                return self._load(current_identity)
            except StoreError:
                raise
            except sqlite3.Error as error:
                if not _is_corruption(error):
                    # Locked / read-only / IO: the file may be
                    # perfectly healthy. Fail loud, keep it, and
                    # let the index state show failed.
                    self._close_conn_quietly()
                    log.error(
                        "Vector DB could not be opened (locked, "
                        "read-only or IO error) — keeping the file "
                        "untouched. Check that "
                        "APISCOPE_SQLITE_VEC_PATH points at a "
                        "writable location not held by another "
                        "process, then reindex.")
                    raise StoreError(
                        "The vector database could not be opened — "
                        "it may be locked by another process or "
                        "read-only. Check that "
                        "APISCOPE_SQLITE_VEC_PATH points at a "
                        "writable location, then reindex."
                    ) from error
                log.warning(
                    "Vector DB is corrupt — quarantining it and "
                    "starting empty; the Java app will re-sync "
                    "the documents.")
                self._quarantine()
                try:
                    fresh = self._load(current_identity)
                except sqlite3.Error as error:
                    raise StoreError(
                        "The vector database could not be opened. "
                        "Check that APISCOPE_SQLITE_VEC_PATH points "
                        "at a writable location, then reindex."
                    ) from error
                return LoadedStore(trusted=fresh.trusted,
                                   retained=fresh.retained,
                                   fingerprint=fresh.fingerprint,
                                   recovered=True)

    def _close_conn_quietly(self) -> None:
        if self._conn is not None:
            try:
                self._conn.close()
            except sqlite3.Error:
                pass
            self._conn = None

    def _load(self, current_identity: str) -> LoadedStore:
        existed = self._path.is_file() and self._path.stat().st_size > 0
        try:
            conn = self._connect()
        except sqlite3.Error:
            if existed:
                raise
            raise StoreError(
                "The vector database could not be created. Check "
                "that APISCOPE_SQLITE_VEC_PATH points at a writable "
                "location, then reindex.") from None
        integrity = conn.execute("PRAGMA integrity_check").fetchone()
        if integrity is None or integrity[0] != "ok":
            raise sqlite3.DatabaseError("integrity_check failed")
        meta = self._meta(conn)
        if meta.get("schema_version") not in (None, SCHEMA_VERSION):
            raise sqlite3.DatabaseError("unknown schema version")
        rows = conn.execute(
            "SELECT doc_pk, id, text, metadata_json, text_hash"
            " FROM documents").fetchall()
        documents: list[tuple[int, Document]] = []
        for doc_pk, doc_id, text, metadata_json, stored_hash in rows:
            if stored_hash != text_hash(text):
                raise sqlite3.DatabaseError("document hash mismatch")
            try:
                metadata = json.loads(metadata_json)
            except (ValueError, RecursionError):
                raise sqlite3.DatabaseError(
                    "document metadata unreadable") from None
            if not isinstance(metadata, dict):
                raise sqlite3.DatabaseError(
                    "document metadata is not an object")
            documents.append((doc_pk, Document(
                id=doc_id, text=text, metadata=metadata)))
        if not documents:
            self._dimension = self._vec_dimension(conn)
            return LoadedStore(trusted=[], retained=[],
                               fingerprint=meta.get("fingerprint"))
        identity = meta.get("embedding_identity")
        dimension = self._vec_dimension(conn)
        meta_dimension = meta.get("embedding_dimension")
        parsed_meta_dimension: Optional[int] = None
        if meta_dimension is not None:
            try:
                parsed_meta_dimension = int(meta_dimension)
            except (TypeError, ValueError):
                # Non-numeric dimension marker: corrupt meta, so the
                # DB is quarantined like any other corruption.
                raise sqlite3.DatabaseError(
                    "embedding dimension marker unreadable") from None
        if identity != current_identity or dimension is None or \
                (parsed_meta_dimension is not None
                 and parsed_meta_dimension != dimension):
            # Identity changed (or marker missing): keep the texts,
            # drop the stale vectors so they can never be queried.
            log.warning(
                "Embedding identity changed — retained documents "
                "will be re-embedded with the current model.")
            self._drop_vec_table(conn)
            conn.execute("DELETE FROM meta WHERE key IN"
                         " ('fingerprint', 'embedding_identity',"
                         "  'embedding_dimension')")
            conn.commit()
            self._dimension = None
            return LoadedStore(
                trusted=[],
                retained=[doc for _pk, doc in documents],
                fingerprint=None)
        vectors = {}
        for rowid, blob in conn.execute(
                "SELECT rowid, embedding FROM vec_documents"):
            vectors[rowid] = _deserialize(blob)
        trusted = []
        for doc_pk, document in documents:
            vector = vectors.get(doc_pk)
            if vector is None or len(vector) != dimension \
                    or not _valid_vector(vector):
                raise sqlite3.DatabaseError(
                    "stored vector missing or invalid")
            trusted.append(IndexedDocument(document=document,
                                           vector=vector))
        self._dimension = dimension
        return LoadedStore(trusted=trusted, retained=[],
                           fingerprint=meta.get("fingerprint"))

    # -- sync (atomic upsert/delete) ---------------------------------------

    def sync(self, indexed: list[IndexedDocument],
             changed_ids: set[str], fingerprint: str,
             identity: str) -> None:
        """Replace the stored set with ``indexed`` in one transaction.

        Only ``changed_ids`` are upserted (unchanged vectors stay);
        documents missing from the set are deleted. A dimension
        change recreates the vec table and upserts everything.
        """
        with self._lock:
            self._closed = False  # explicit lifecycle reopen
            for item in indexed:
                if not _valid_vector(item.vector):
                    raise StoreError(
                        "An embedding vector was invalid, so the "
                        "vector database was not updated. Reindex "
                        "with a working embedding model.")
            if indexed and any(len(item.vector) != len(indexed[0].vector)
                               for item in indexed):
                raise StoreError(
                    "Embedding vectors had mixed dimensions, so the "
                    "vector database was not updated. Reindex with "
                    "one embedding model.")
            try:
                conn = self._connect()
                dimension = len(indexed[0].vector) if indexed else None
                with conn:  # transaction: commit/rollback as a unit
                    current_dimension = self._vec_dimension(conn)
                    recreate = dimension is not None and \
                        current_dimension != dimension
                    if recreate:
                        self._drop_vec_table(conn)
                        conn.execute(
                            "CREATE VIRTUAL TABLE vec_documents"
                            " USING vec0(embedding"
                            f" float[{dimension}]"
                            " distance_metric=cosine)")
                        changed_ids = {item.document.id
                                       for item in indexed}
                    keep_ids = [item.document.id for item in indexed]
                    if keep_ids:
                        placeholders = ",".join("?" * len(keep_ids))
                        stale = [row[0] for row in conn.execute(
                            "SELECT doc_pk FROM documents"
                            f" WHERE id NOT IN ({placeholders})",
                            keep_ids)]
                    else:
                        stale = [row[0] for row in conn.execute(
                            "SELECT doc_pk FROM documents")]
                    for doc_pk in stale:
                        if current_dimension is not None \
                                and not recreate:
                            conn.execute(
                                "DELETE FROM vec_documents"
                                " WHERE rowid = ?", (doc_pk,))
                        conn.execute(
                            "DELETE FROM documents WHERE doc_pk = ?",
                            (doc_pk,))
                    for item in indexed:
                        if item.document.id not in changed_ids:
                            continue
                        document = item.document
                        conn.execute(
                            "INSERT INTO documents"
                            " (id, text, metadata_json, text_hash)"
                            " VALUES (?, ?, ?, ?)"
                            " ON CONFLICT(id) DO UPDATE SET"
                            " text=excluded.text,"
                            " metadata_json=excluded.metadata_json,"
                            " text_hash=excluded.text_hash",
                            (document.id, document.text,
                             _metadata_json(document.metadata),
                             document.hash))
                        doc_pk = conn.execute(
                            "SELECT doc_pk FROM documents WHERE id = ?",
                            (document.id,)).fetchone()[0]
                        conn.execute(
                            "DELETE FROM vec_documents WHERE rowid = ?",
                            (doc_pk,))
                        conn.execute(
                            "INSERT INTO vec_documents"
                            " (rowid, embedding) VALUES (?, ?)",
                            (doc_pk, _serialize(item.vector)))
                    meta = {
                        "schema_version": SCHEMA_VERSION,
                        "embedding_identity": identity,
                        "fingerprint": fingerprint,
                    }
                    if dimension is not None:
                        meta["embedding_dimension"] = str(dimension)
                    else:
                        # Empty sync: no stale dimension/vec table
                        # may survive claiming a vector space.
                        self._drop_vec_table(conn)
                        conn.execute(
                            "DELETE FROM meta WHERE key ="
                            " 'embedding_dimension'")
                    conn.executemany(
                        "INSERT INTO meta (key, value) VALUES (?, ?)"
                        " ON CONFLICT(key) DO UPDATE"
                        " SET value=excluded.value",
                        sorted(meta.items()))
                self._dimension = dimension
                self._chmod_files()
            except StoreError:
                raise
            except sqlite3.Error as error:
                raise StoreError(
                    "Could not save the vector database — check "
                    "that APISCOPE_SQLITE_VEC_PATH points at a "
                    "writable location, then reindex.") from error

    def _drop_vec_table(self, conn: sqlite3.Connection) -> None:
        conn.execute("DROP TABLE IF EXISTS vec_documents")

    # -- query ---------------------------------------------------------------

    def query(self, vector: list[float],
              limit: int) -> Optional[list[tuple[str, float]]]:
        """KNN cosine search: [(document_id, similarity)] best first.

        Returns None when KNN cannot answer (no vec table yet, or
        the query dimension differs during an identity change) so
        retrieval can fall back to keyword/in-memory scoring.
        """
        with self._lock:
            if self._closed:
                return None
            if not vector or not all(
                    isinstance(v, (int, float))
                    and not isinstance(v, bool) and math.isfinite(v)
                    for v in vector):
                return None
            try:
                conn = self._connect()
                dimension = self._vec_dimension(conn)
                if dimension is None or dimension != len(vector) \
                        or limit <= 0:
                    return None
                rows = conn.execute(
                    "SELECT d.id, v.distance FROM ("
                    " SELECT rowid, distance FROM vec_documents"
                    " WHERE embedding match ? AND k = ?"
                    ") v JOIN documents d ON d.doc_pk = v.rowid"
                    " ORDER BY v.distance",
                    (_serialize(vector), limit)).fetchall()
            except sqlite3.Error:
                log.warning("Vector KNN query failed; retrieval "
                            "falls back to keyword scoring.")
                return None
            # sqlite-vec cosine distance = 1 - cosine similarity;
            # a zero vector has NULL distance (similarity 0).
            return [(doc_id, 0.0 if distance is None
                     else 1.0 - float(distance))
                    for doc_id, distance in rows]

    def close(self) -> None:
        """Checkpoint the WAL and close; load/sync reopen explicitly,
        query stays closed until then."""
        with self._lock:
            self._closed = True
            if self._conn is not None:
                try:
                    self._conn.execute(
                        "PRAGMA wal_checkpoint(TRUNCATE)")
                except sqlite3.Error:
                    pass
                self._conn.close()
                self._conn = None

    def _quarantine(self) -> None:
        """Move a corrupt DB (and WAL sidecars) aside, or delete it.

        Sidecars move first and every file must be gone before a
        fresh DB is created — a stale -wal beside a fresh DB file
        could be replayed into it. If anything cannot be moved or
        deleted, raise StoreError instead of starting fresh.
        Quarantine names are unique (timestamp + random suffix) and
        only the newest ``quarantine_retention`` sets are kept.
        """
        if self._conn is not None:
            try:
                self._conn.close()
            except sqlite3.Error:
                pass
            self._conn = None
        stamp = datetime.now().strftime("%Y%m%d%H%M%S%f")
        unique = f"{stamp}-{uuid.uuid4().hex[:8]}"
        for suffix in ("-wal", "-shm", ""):
            source = Path(str(self._path) + suffix)
            if not source.is_file():
                continue
            target = Path(str(self._path)
                          + f".quarantined-{unique}" + suffix)
            try:
                os.replace(source, target)
                _chmod_private(target, 0o600)
                continue
            except OSError:
                pass
            try:
                source.unlink(missing_ok=True)
            except OSError:
                pass
            if source.exists():
                log.error(
                    "Could not quarantine or delete the corrupt "
                    "vector DB file — please remove it manually: %s",
                    source.name)
                raise StoreError(
                    "The corrupt vector database could not be moved "
                    "aside. Remove the file at "
                    "APISCOPE_SQLITE_VEC_PATH (and its -wal/-shm "
                    "sidecars) manually, then reindex.")
        log.warning("Quarantined corrupt vector DB file")
        self._prune_quarantines()

    def _prune_quarantines(self) -> None:
        """Keep only the newest quarantine sets beside the DB."""
        prefix = self._path.name + ".quarantined-"
        try:
            candidates = [entry for entry in
                          self._path.parent.iterdir()
                          if entry.name.startswith(prefix)
                          and entry.is_file()]
        except OSError:
            return
        sets: dict[str, list[Path]] = {}
        for entry in candidates:
            key = entry.name[len(prefix):]
            for suffix in ("-wal", "-shm"):
                if key.endswith(suffix):
                    key = key[: -len(suffix)]
                    break
            sets.setdefault(key, []).append(entry)
        ordered = sorted(
            sets.values(),
            key=lambda files: max(f.stat().st_mtime for f in files),
            reverse=True)
        # Keep newest sets within BOTH the count cap and the byte
        # cap; the newest set is always kept (it is the evidence
        # for the latest corruption), older sets beyond either cap
        # are pruned.
        kept_bytes = 0
        for position, files in enumerate(ordered):
            size = 0
            for entry in files:
                try:
                    size += entry.stat().st_size
                except OSError:
                    pass
            if position == 0:
                kept_bytes = size
                continue
            if position < self._quarantine_retention \
                    and kept_bytes + size \
                    <= self._quarantine_max_bytes:
                kept_bytes += size
                continue
            for entry in files:
                try:
                    entry.unlink(missing_ok=True)
                except OSError:
                    log.warning("Could not prune an old quarantined "
                                "vector DB file")
