"""Wiring: build every service from settings (dependency injection).

One place constructs the object graph so routes and tests depend on
small service interfaces, not on construction details. The optional
httpx transport lets tests stub every provider call — no network.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Optional

import httpx

from .chat.service import ChatService
from .index.service import IndexService
from .index.store import VectorStoreFile
from .llm.catalogs import ModelCatalogService
from .llm.runtime_config import RuntimeLlmConfig
from .llm.usage import UsageRecorder
from .mock.service import MockDataService
from .retrieval.service import RetrievalService
from .settings import Settings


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


def build_services(settings: Settings,
                   transport: Optional[httpx.AsyncBaseTransport] = None
                   ) -> Services:
    usage = UsageRecorder(max_entries=settings.llm_usage_max_entries)
    runtime = RuntimeLlmConfig(settings, usage, transport=transport)
    index = IndexService(runtime, VectorStoreFile(
        settings.vector_store_path))
    retrieval = RetrievalService(settings, runtime)
    chat = ChatService(settings, runtime, index, retrieval)
    return Services(
        settings=settings,
        usage=usage,
        runtime=runtime,
        index=index,
        retrieval=retrieval,
        chat=chat,
        mock_data=MockDataService(runtime),
        catalogs=ModelCatalogService(settings, runtime,
                                     transport=transport),
    )
