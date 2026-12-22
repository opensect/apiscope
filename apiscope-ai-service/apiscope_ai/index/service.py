"""Index state machine + background indexing worker.

Full-set sync semantics: the Java app sends the complete document
set; new/changed documents are embedded (vectors reused for
unchanged id + text hash under the same embedding identity), missing
documents are deleted, and the result is persisted to the
SQLite/sqlite-vec store in one transaction. The store loads in the
background at startup (``/health`` answers immediately, ``/ready``
waits for the load); indexing runs in the background with
``empty|indexing|ready|failed`` transitions; syncs arriving
mid-index queue behind the running job (latest full set wins) so an
embedding change always ends with a single-model index. If the
embedding provider is down the state is ``failed`` with a
plain-English error and the documents are retained for reindex;
any previously indexed set keeps serving retrieval.
"""

from __future__ import annotations

import asyncio
import logging
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Optional

from ..errors import ApiError
from ..llm.runtime_config import RuntimeLlmConfig
from .documents import Document, IndexedDocument, fingerprint
from .store import StoreError, VectorStorePort

log = logging.getLogger("apiscope_ai.index")


@dataclass
class _Job:
    documents: Optional[list[Document]]  # None = reindex retained set
    fingerprint: Optional[str]
    force: bool  # re-embed everything, ignore reuse


class IndexService:
    def __init__(self, runtime: RuntimeLlmConfig,
                 store: VectorStorePort, metrics=None,
                 embedding_concurrency: int = 8,
                 load_timeout_seconds: float = 30.0) -> None:
        self._embedding_concurrency = max(1, embedding_concurrency)
        self._load_timeout_seconds = max(0.001, load_timeout_seconds)
        self._runtime = runtime
        self._store = store
        self._metrics = metrics
        self._state = "indexing"
        self._error: Optional[str] = None
        self._last_indexed_at: Optional[str] = None
        self._retained: list[Document] = []
        self._indexed: list[IndexedDocument] = []
        self._indexed_fingerprint: Optional[str] = None
        self._vector_identity: Optional[str] = None
        self._pending: Optional[_Job] = None
        self._wakeup = asyncio.Event()
        self._worker: Optional[asyncio.Task] = None
        self._loading = True
        self._loaded = asyncio.Event()
        self._sync_arrived = False
        self._started = False
        self._stopped = False
        self._ever_loaded = False
        self._version = 0

    # -- startup ------------------------------------------------------------

    async def start(self) -> None:
        """Start (or restart after stop) the indexing worker."""
        self._started = True
        self._stopped = False
        if self._ever_loaded and self._pending is None \
                and self._retained \
                and await asyncio.to_thread(
                    fingerprint, list(self._retained)) \
                != self._indexed_fingerprint:
            # A job cancelled by stop() (or failed before it) left
            # retained documents unindexed: requeue on restart.
            self._pending = _Job(documents=list(self._retained),
                                 fingerprint=None, force=False)
            self._state = "indexing"
        if self._worker is None or self._worker.done():
            self._worker = asyncio.create_task(self._run_worker())
            self._wakeup.set()

    async def stop(self) -> None:
        self._stopped = True
        if self._worker is not None:
            self._worker.cancel()
            try:
                await self._worker
            except asyncio.CancelledError:
                pass
            self._worker = None
        # Graceful shutdown: checkpoint the WAL and close the DB so
        # the file on disk is complete for the next start. A persist
        # thread still running holds the store lock, so close()
        # drains behind it instead of racing it.
        await asyncio.to_thread(self._store.close)

    @property
    def loading(self) -> bool:
        return self._loading

    async def wait_loaded(self) -> None:
        """Wait for the startup store load (chat path; load is local).

        Bounded by the configured load timeout: a wedged load
        answers a plain 503 ``index-not-ready`` instead of hanging
        the chat request forever.
        """
        if self._loading:
            try:
                async with asyncio.timeout(
                        self._load_timeout_seconds):
                    await self._loaded.wait()
            except TimeoutError:
                raise ApiError(
                    503,
                    "The endpoint index is still loading — wait a "
                    "moment, then ask again.",
                    "index-not-ready") from None

    @property
    def queue_depth(self) -> int:
        """Indexing jobs queued behind the running job (0 or 1:
        latest full set wins)."""
        return 1 if self._pending is not None else 0

    async def _load_from_disk(self) -> None:
        identity = self._runtime.embedding_snapshot()[0].identity()
        try:
            loaded = await asyncio.to_thread(
                self._store.load, identity)
        except StoreError as error:
            self._loading = False
            self._loaded.set()
            self._fail(str(error))
            return
        except Exception:
            log.exception("Vector store load failed")
            self._loading = False
            self._loaded.set()
            self._fail("The vector database could not be loaded — "
                       "check APISCOPE_SQLITE_VEC_PATH, then reindex.")
            return
        if loaded.recovered and self._metrics is not None:
            self._metrics.record_store_recovery()
        self._ever_loaded = True
        if loaded.trusted:
            self._indexed = loaded.trusted
            self._version += 1
            if not self._sync_arrived:
                self._retained = [item.document
                                  for item in loaded.trusted]
            self._indexed_fingerprint = loaded.fingerprint
            self._vector_identity = identity
            if self._pending is None:
                self._state = "ready"
            log.info("Vector store loaded: %d documents",
                     len(self._indexed))
        elif loaded.retained:
            # Identity changed: re-embed retained docs.
            if not self._sync_arrived:
                self._retained = loaded.retained
            if self._pending is None:
                self._pending = _Job(documents=None, fingerprint=None,
                                     force=True)
            self._state = "indexing"
        elif self._pending is None:
            self._state = "empty"
            if loaded.fingerprint is not None:
                # A persisted empty sync: remember its fingerprint
                # and identity so a repeat empty sync can skip.
                self._indexed_fingerprint = loaded.fingerprint
                self._vector_identity = identity
        self._loading = False
        self._loaded.set()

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

    @property
    def document_count(self) -> int:
        return len(self._indexed)

    @property
    def retained_document_count(self) -> int:
        return len(self._retained)

    def indexed_documents(self) -> list[IndexedDocument]:
        return list(self._indexed)

    def indexed_snapshot(self):
        """(documents, vector_identity, version) read together, so
        retrieval embeds the query for exactly the index it searches."""
        return list(self._indexed), self._vector_identity, self._version

    # -- requests ---------------------------------------------------------------

    def sync(self, documents: list[Document],
             sync_fingerprint: Optional[str],
             force: bool = False) -> dict:
        """Queue a full-set sync; returns the 202 body.

        ``force`` re-embeds every document in the same single job
        (manual reindex), instead of sync-then-reindex embedding twice.
        """
        self._sync_arrived = True
        deduped: dict[str, Document] = {}
        for document in documents:
            deduped[document.id] = document
        unique = list(deduped.values())
        self._retained = unique
        # The supplied fingerprint is never trusted for the skip
        # decision: it is unverified caller input and its algorithm
        # is the caller's. Always compute our own (IDs + text +
        # canonical metadata).
        self._queue(_Job(documents=unique,
                         fingerprint=fingerprint(unique),
                         force=force))
        return {"state": self._state,
                "documentCount": len(self._indexed),
                "retainedDocumentCount": len(unique)}

    async def sync_async(self, documents: list[Document],
                         sync_fingerprint: Optional[str],
                         force: bool = False) -> dict:
        """``sync`` with the fingerprint computed off the event loop
        (a full-set fingerprint over many documents is CPU work)."""
        deduped: dict[str, Document] = {}
        for document in documents:
            deduped[document.id] = document
        unique = list(deduped.values())
        computed = await asyncio.to_thread(fingerprint, unique)
        self._sync_arrived = True
        self._retained = unique
        self._queue(_Job(documents=unique, fingerprint=computed,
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
        # Restartable worker: if it died (or was never restarted
        # after a stop/start cycle) and we are started, revive it.
        if self._started and not self._stopped and (
                self._worker is None or self._worker.done()):
            try:
                asyncio.get_running_loop()
            except RuntimeError:
                return
            self._worker = asyncio.create_task(self._run_worker())

    # -- worker -----------------------------------------------------------------

    async def _run_worker(self) -> None:
        if not self._ever_loaded:
            try:
                await self._load_from_disk()
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("Vector store load failed")
                self._loading = False
                self._loaded.set()
                self._fail("The vector database could not be loaded — "
                           "check APISCOPE_SQLITE_VEC_PATH, then "
                           "reindex.")
        while True:
            await self._wakeup.wait()
            self._wakeup.clear()
            while self._pending is not None:
                job = self._pending
                self._pending = None
                try:
                    await self._run_job(job)
                except asyncio.CancelledError:
                    raise
                except Exception:
                    # One bad job must never kill the worker: log,
                    # mark failed, keep serving the previous index
                    # and keep looping for the next sync/reindex.
                    log.exception("Indexing job failed")
                    self._fail(
                        "Indexing failed unexpectedly — the previous "
                        "index keeps serving. Check the embedding "
                        "provider settings, then reindex.")

    async def _run_job(self, job: _Job) -> None:
        documents = job.documents if job.documents is not None \
            else list(self._retained)
        job_fingerprint = job.fingerprint or await asyncio.to_thread(
            fingerprint, documents)
        # Snapshot side+client together: this job embeds and records
        # exactly one identity, even if runtime config changes
        # mid-job (the config change queues its own reindex behind).
        side, embedding_client = self._runtime.embedding_snapshot()
        identity = side.identity()
        if not documents:
            previous = self._snapshot_state()
            self._indexed = []
            self._indexed_fingerprint = job_fingerprint
            self._vector_identity = identity
            if not await self._persist(job_fingerprint, set(), identity):
                self._restore_state(previous)
                return
            self._version += 1
            self._state = "empty"
            self._error = None
            return
        if not job.force \
                and job_fingerprint == self._indexed_fingerprint \
                and identity == self._vector_identity \
                and len(self._indexed) == len(documents):
            # Verified up to date: no embedding calls (Java skip rule).
            self._state = "ready"
            self._error = None
            return
        if embedding_client is None:
            self._fail(self._runtime.embedding_problem()
                       or "No embedding model is configured.")
            return
        reusable: dict[str, IndexedDocument] = {}
        if not job.force and identity == self._vector_identity:
            reusable = {item.document.id: item for item in self._indexed}
        indexed: list[Optional[IndexedDocument]] = [None] * len(documents)
        changed_ids: set[str] = set()
        to_embed: list[int] = []
        for position, document in enumerate(documents):
            previous = reusable.get(document.id)
            if previous is not None \
                    and previous.document.hash == document.hash:
                indexed[position] = IndexedDocument(
                    document=document, vector=previous.vector)
                if previous.document.metadata != document.metadata:
                    # Vector reused, but stored metadata is stale.
                    changed_ids.add(document.id)
            else:
                to_embed.append(position)
                changed_ids.add(document.id)
        try:
            vectors = await self._embed_parallel(
                embedding_client,
                [documents[position] for position in to_embed],
                bypass_cache=job.force)
        except Exception as ex:
            log.warning("Embedding failed during indexing: %s",
                        type(ex).__name__)
            self._fail("Embedding failed — is the embedding model "
                       "reachable? Check the embedding provider "
                       "settings, then reindex. The documents are kept "
                       "for the next reindex.")
            return
        for position, vector in zip(to_embed, vectors):
            indexed[position] = IndexedDocument(
                document=documents[position], vector=vector)
        final = [item for item in indexed if item is not None]
        previous = self._snapshot_state()
        self._indexed = final
        self._indexed_fingerprint = job_fingerprint
        self._vector_identity = identity
        if not await self._persist(job_fingerprint, changed_ids,
                                   identity):
            # Persist failed: restore fingerprint/identity/indexed
            # set so in-memory state never claims the new set is
            # stored (the previous index keeps serving).
            self._restore_state(previous)
            return  # _persist recorded the failure
        self._version += 1
        self._state = "ready"
        self._error = None
        self._last_indexed_at = datetime.now(timezone.utc).isoformat() \
            .replace("+00:00", "Z")
        log.info("Indexed %d endpoint documents", len(final))

    def _snapshot_state(self):
        return (self._indexed, self._indexed_fingerprint,
                self._vector_identity)

    def _restore_state(self, snapshot) -> None:
        (self._indexed, self._indexed_fingerprint,
         self._vector_identity) = snapshot

    async def _embed_parallel(self, embedding_client,
                              documents: list[Document],
                              bypass_cache: bool
                              ) -> list[tuple[float, ...]]:
        """Bounded parallel embedding, order preserved.

        The first failure cancels the rest and is the
        error reported; no partial result is ever indexed.
        """
        if not documents:
            return []
        semaphore = asyncio.Semaphore(self._embedding_concurrency)

        async def embed_one(document: Document):
            async with semaphore:
                result = await embedding_client.embed(
                    document.text, record_tokens=False,
                    bypass_cache=bypass_cache)
                return tuple(result.vector)

        tasks = [asyncio.ensure_future(embed_one(document))
                 for document in documents]
        try:
            done, pending = await asyncio.wait(
                tasks, return_when=asyncio.FIRST_EXCEPTION)
            failures = [task for task in done
                        if not task.cancelled()
                        and task.exception() is not None]
            if failures:
                for task in pending:
                    task.cancel()
                await asyncio.gather(*pending,
                                     return_exceptions=True)
                raise min(failures, key=tasks.index).exception()
            if pending:
                # No failure yet: wait for the remainder (the first
                # wait only returns early on completion of all or a
                # failure, so this is the all-done path in practice).
                await asyncio.gather(*pending)
            return [task.result() for task in tasks]
        except asyncio.CancelledError:
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            raise

    async def _persist(self, job_fingerprint: str,
                       changed_ids: set[str], identity: str) -> bool:
        try:
            await asyncio.to_thread(
                self._store.sync, list(self._indexed), changed_ids,
                job_fingerprint, identity)
        except StoreError as error:
            log.warning("Could not save the vector store")
            self._fail(str(error))
            return False
        except Exception:
            log.exception("Could not save the vector store")
            self._fail("Could not save the vector database — check "
                       "that APISCOPE_SQLITE_VEC_PATH points at a "
                       "writable location, then reindex.")
            return False
        return True

    async def query_similar(
            self, vector: list[float], limit: int,
            expected_identity: Optional[str] = None
            ) -> Optional[list[tuple[IndexedDocument, float]]]:
        """sqlite-vec KNN over the indexed set, best first.

        None means KNN could not answer (dimension change in
        flight); retrieval then falls back to in-memory scoring.
        """
        if self._loading or not self._indexed:
            return []
        if expected_identity is not None \
                and expected_identity != self._vector_identity:
            # Index changed identity under the caller: KNN over the
            # new vectors with an old-identity query would be wrong.
            # None makes retrieval score its snapshot in memory.
            return None
        try:
            rows = await asyncio.to_thread(
                self._store.query, vector, limit)
        except StoreError:
            # Store unusable (e.g. extension/IO): degrade to
            # keyword-only retrieval instead of failing chat.
            log.warning("Vector store query failed; retrieval "
                        "degrades to keyword scoring.")
            return []
        if rows is None:
            return None
        by_id = {item.document.id: item for item in self._indexed}
        return [(by_id[doc_id], similarity)
                for doc_id, similarity in rows if doc_id in by_id]

    def _fail(self, message: str) -> None:
        self._state = "failed"
        self._error = message
