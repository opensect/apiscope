"""Index state machine + background indexing worker.

Full-set sync semantics: the Java app sends the complete document
set; new/changed documents are embedded (vectors reused for
unchanged id + text hash under the same embedding identity), missing
documents are deleted, and the result is persisted. Indexing runs in
the background with ``empty|indexing|ready|failed`` transitions;
syncs arriving mid-index queue behind the running job (latest full
set wins) so an embedding change always ends with a single-model
index. If the embedding provider is down the state is ``failed``
with a plain-English error and the documents are retained for
reindex; any previously indexed set keeps serving retrieval.
"""

from __future__ import annotations

import asyncio
import logging
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Optional

from ..llm.runtime_config import RuntimeLlmConfig
from .documents import Document, IndexedDocument, fingerprint
from .store import VectorStoreFile

log = logging.getLogger("apiscope_ai.index")


@dataclass
class _Job:
    documents: Optional[list[Document]]  # None = reindex retained set
    fingerprint: Optional[str]
    force: bool  # re-embed everything, ignore reuse


class IndexService:
    def __init__(self, runtime: RuntimeLlmConfig,
                 store: VectorStoreFile) -> None:
        self._runtime = runtime
        self._store = store
        self._state = "empty"
        self._error: Optional[str] = None
        self._last_indexed_at: Optional[str] = None
        self._retained: list[Document] = []
        self._indexed: list[IndexedDocument] = []
        self._indexed_fingerprint: Optional[str] = None
        self._vector_identity: Optional[str] = None
        self._pending: Optional[_Job] = None
        self._wakeup = asyncio.Event()
        self._worker: Optional[asyncio.Task] = None
        self._load_from_disk()

    # -- startup ------------------------------------------------------------

    def _load_from_disk(self) -> None:
        loaded = self._store.load(self._runtime.embedding_identity())
        if loaded.trusted:
            self._indexed = loaded.trusted
            self._retained = [item.document for item in loaded.trusted]
            self._indexed_fingerprint = loaded.fingerprint
            self._vector_identity = self._runtime.embedding_identity()
            self._state = "ready"
            log.info("Vector store loaded: %d documents",
                     len(self._indexed))
        elif loaded.retained:
            # Identity changed / marker missing: re-embed retained docs.
            self._retained = loaded.retained
            self._pending = _Job(documents=None, fingerprint=None,
                                 force=True)
            self._state = "indexing"

    async def start(self) -> None:
        if self._worker is None:
            self._worker = asyncio.create_task(self._run_worker())
            self._wakeup.set()

    async def stop(self) -> None:
        if self._worker is not None:
            self._worker.cancel()
            try:
                await self._worker
            except asyncio.CancelledError:
                pass
            self._worker = None

    # -- status ---------------------------------------------------------------

    def status(self) -> dict:
        return {
            "state": self._state,
            # documentCount is what chat can actually search (indexed);
            # retainedDocumentCount is the last synced set, kept for
            # reindex/recovery even while indexing or after a failure.
            "documentCount": len(self._indexed),
            "retainedDocumentCount": len(self._retained),
            "error": self._error,
            "lastIndexedAt": self._last_indexed_at,
            "chat": self._runtime.chat_index_view(),
            "embedding": self._runtime.embedding_index_view(),
        }

    @property
    def state(self) -> str:
        return self._state

    def indexed_documents(self) -> list[IndexedDocument]:
        return list(self._indexed)

    # -- requests ---------------------------------------------------------------

    def sync(self, documents: list[Document],
             sync_fingerprint: Optional[str],
             force: bool = False) -> dict:
        """Queue a full-set sync; returns the 202 body.

        ``force`` re-embeds every document in the same single job
        (manual reindex), instead of sync-then-reindex embedding twice.
        """
        deduped: dict[str, Document] = {}
        for document in documents:
            deduped[document.id] = document
        unique = list(deduped.values())
        self._retained = unique
        self._queue(_Job(documents=unique,
                         fingerprint=sync_fingerprint
                         or fingerprint(unique),
                         force=force))
        return {"state": self._state,
                "documentCount": len(self._indexed),
                "retainedDocumentCount": len(unique)}

    def reindex(self) -> dict:
        """Queue a forced re-embed of all retained documents."""
        self._queue(_Job(documents=None, fingerprint=None, force=True))
        return {"state": self._state,
                "documentCount": len(self._indexed),
                "retainedDocumentCount": len(self._retained)}

    def _queue(self, job: _Job) -> None:
        if self._state != "indexing":
            self._state = "indexing"
        self._pending = job
        self._wakeup.set()

    # -- worker -----------------------------------------------------------------

    async def _run_worker(self) -> None:
        while True:
            await self._wakeup.wait()
            self._wakeup.clear()
            while self._pending is not None:
                job = self._pending
                self._pending = None
                await self._run_job(job)

    async def _run_job(self, job: _Job) -> None:
        documents = job.documents if job.documents is not None \
            else list(self._retained)
        job_fingerprint = job.fingerprint or fingerprint(documents)
        if not documents:
            self._indexed = []
            self._indexed_fingerprint = job_fingerprint
            self._vector_identity = self._runtime.embedding_identity()
            if not self._persist(job_fingerprint):
                return
            self._state = "empty"
            self._error = None
            return
        identity = self._runtime.embedding_identity()
        if not job.force \
                and job_fingerprint == self._indexed_fingerprint \
                and identity == self._vector_identity \
                and len(self._indexed) == len(documents):
            # Verified up to date: no embedding calls (Java skip rule).
            self._state = "ready"
            self._error = None
            return
        embedding_client = self._runtime.embedding_client()
        if embedding_client is None:
            self._fail(self._runtime.embedding_problem()
                       or "No embedding model is configured.")
            return
        reusable: dict[str, IndexedDocument] = {}
        if not job.force and identity == self._vector_identity:
            reusable = {item.document.id: item for item in self._indexed}
        indexed: list[IndexedDocument] = []
        try:
            for document in documents:
                previous = reusable.get(document.id)
                if previous is not None \
                        and previous.document.hash == document.hash:
                    indexed.append(IndexedDocument(
                        document=document, vector=previous.vector))
                    continue
                result = await embedding_client.embed(
                    document.text, record_tokens=False)
                indexed.append(IndexedDocument(
                    document=document, vector=tuple(result.vector)))
        except Exception as ex:
            log.warning("Embedding failed during indexing: %s",
                        type(ex).__name__)
            self._fail("Embedding failed — is the embedding model "
                       "reachable? Check the embedding provider "
                       "settings, then reindex. The documents are kept "
                       "for the next reindex.")
            return
        self._indexed = indexed
        self._indexed_fingerprint = job_fingerprint
        self._vector_identity = identity
        if not self._persist(job_fingerprint):
            return  # _persist recorded the failure
        self._state = "ready"
        self._error = None
        self._last_indexed_at = datetime.now(timezone.utc).isoformat() \
            .replace("+00:00", "Z")
        log.info("Indexed %d endpoint documents", len(indexed))

    def _persist(self, job_fingerprint: str) -> bool:
        try:
            self._store.save(self._indexed)
        except OSError:
            log.warning("Could not save the vector store")
            self._fail("Could not save the vector store — check that "
                       "APISCOPE_VECTOR_STORE_PATH points at a writable "
                       "location, then reindex.")
            return False
        try:
            self._store.write_marker(
                job_fingerprint,
                self._vector_identity or self._runtime.embedding_identity(),
                [item.document.id for item in self._indexed])
        except OSError:
            # Not fatal: the store itself is updated. Delete any previous
            # marker so a stale one cannot vouch for the new store.
            self._store.delete_marker()
            log.warning("Could not write vector store marker")
        return True

    def _fail(self, message: str) -> None:
        self._state = "failed"
        self._error = message
