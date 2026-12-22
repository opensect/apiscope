"""Wiring: build every service from settings (dependency injection).

One place constructs the object graph so routes and tests depend on
small service interfaces, not on construction details. One shared
HTTP client/connection pool serves every provider and catalogue
call; the optional httpx transport lets tests stub provider calls.
Startup load and the parent-death watchdog run as background tasks:
``ready`` turns true once the vector store has loaded.
"""

from __future__ import annotations

import asyncio
import logging
from dataclasses import dataclass, field
from typing import Optional

from .chat.service import ChatService
from .index.service import IndexService
from .index.store import SqliteVecStore
from .llm.catalogs import ModelCatalogService
from .llm.catalogue_cache import CatalogueCache
from .llm.embedding_cache import EmbeddingCache
from .llm.runtime_config import RuntimeLlmConfig
from .llm.usage import UsageRecorder
from .mock.service import MockDataService
from .observability import Metrics
from .retrieval.service import RetrievalService
from .settings import Settings, non_loopback_warning
from .transport import SharedHttpClient, as_http_client
from .watchdog import watch_parent

log = logging.getLogger("apiscope_ai.services")


@dataclass
class Services:
    settings: Settings
    usage: UsageRecorder
    runtime: RuntimeLlmConfig
    index: IndexService
    retrieval: RetrievalService
    chat: ChatService
    mock_data: MockDataService
    catalogs: ModelCatalogService
    http: SharedHttpClient = field(default_factory=SharedHttpClient)
    metrics: Metrics = field(default_factory=Metrics)
    _watchdog: Optional[asyncio.Task] = field(
        default=None, repr=False)
    _started: bool = field(default=False, repr=False)
    _stopping: bool = field(default=False, repr=False)

    @property
    def ready(self) -> bool:
        """Startup load finished and not shutting down."""
        return self._started and not self._stopping \
            and not self.index.loading

    async def start(self) -> None:
        warning = non_loopback_warning(self.settings)
        if warning:
            log.warning("%s", warning)
        _startup_validation_warnings(self.settings, self.runtime)
        self._started = True
        self._stopping = False
        self.http.reopen()  # explicit restart after a stop
        await self.index.start()
        if self.settings.parent_pid is not None \
                and self._watchdog is None:
            log.info("Parent watchdog enabled (pid=%d, poll=%.1fs)",
                     self.settings.parent_pid,
                     self.settings.parent_poll_seconds)
            self._watchdog = asyncio.create_task(watch_parent(
                self.settings.parent_pid,
                self.settings.parent_poll_seconds))

    async def stop(self) -> None:
        self._stopping = True
        if self._watchdog is not None:
            self._watchdog.cancel()
            try:
                await self._watchdog
            except asyncio.CancelledError:
                pass
            self._watchdog = None
        await self.index.stop()  # flushes + closes the vector DB
        await self.http.aclose()


def build_services(settings: Settings, transport=None) -> Services:
    metrics = Metrics()
    http = as_http_client(
        transport,
        max_concurrency=settings.llm_max_concurrency,
        max_connections=settings.llm_max_connections,
        metrics=metrics,
        max_response_bytes=settings.llm_max_response_bytes,
        max_stream_line_bytes=settings.llm_max_stream_line_bytes,
        max_stream_total_bytes=settings.llm_max_stream_total_bytes)
    usage = UsageRecorder(max_entries=settings.llm_usage_max_entries)
    embedding_cache = EmbeddingCache(
        max_entries=settings.embedding_cache_max_entries,
        metrics=metrics,
        max_bytes=settings.embedding_cache_max_bytes)
    runtime = RuntimeLlmConfig(settings, usage, transport=http,
                               embedding_cache=embedding_cache)
    index = IndexService(
        runtime,
        SqliteVecStore(
            settings.vector_db_path,
            quarantine_retention=settings.vector_db_quarantine_retention,
            quarantine_max_bytes=
            settings.vector_db_quarantine_max_bytes),
        metrics=metrics,
        embedding_concurrency=settings.llm_max_concurrency,
        load_timeout_seconds=settings.index_load_timeout_seconds)
    retrieval = RetrievalService(settings, runtime, vector_index=index)
    chat = ChatService(settings, runtime, index, retrieval)
    return Services(
        settings=settings,
        usage=usage,
        runtime=runtime,
        index=index,
        retrieval=retrieval,
        chat=chat,
        mock_data=MockDataService(runtime),
        catalogs=ModelCatalogService(
            settings, runtime, transport=http,
            cache=CatalogueCache(
                ttl_seconds=settings.llm_models_cache_ttl_seconds,
                metrics=metrics)),
        http=http,
        metrics=metrics,
    )


def _startup_validation_warnings(settings: Settings,
                                 runtime: RuntimeLlmConfig) -> None:
    """Plain startup validation: provider names + prompt placeholder.

    Unknown provider names already surface as a plain not-configured
    problem on the sides (never a startup crash — the UI must be
    able to show and fix it); log them loudly at startup too, along
    with a custom system prompt missing its ``{context}``
    placeholder (which falls back to the default prompt).
    """
    for label, side in (("chat", runtime.initial_sides().chat),
                        ("embedding",
                         runtime.initial_sides().embedding)):
        if side.problem and "Invalid APISCOPE_LLM" in side.problem:
            log.warning("Startup validation (%s): %s", label,
                        side.problem)
    prompt = settings.system_prompt
    if prompt and prompt.strip() and "{context}" not in prompt:
        log.warning(
            "APISCOPE_SYSTEM_PROMPT does not contain the {context} "
            "placeholder, so it is being ignored and the default "
            "prompt is used instead.")
