"""Per-provider model catalogues + the resolving catalogue service.

Port of Java ``LlmModelCatalogService`` and the starter catalogues:
the requested provider need not be the selected one (with only
``GEMINI_API_KEY`` set, ``?provider=gemini`` lists Gemini models).
Key and base URL always resolve as a pair from the same source for
exactly the requested provider (entered → runtime override side →
configured side → provider env); the generic
``APISCOPE_LLM_API_KEY``/base URL belong to the selected provider
only and are never sent to another provider's host. An entered key
is used for one upstream call only — never stored, logged or
returned, and never in a URL.
Models are sorted chat-capable first, then embedding-only, then the
rest, A–Z by id, with configured-model markers applied.
"""

from __future__ import annotations

import time
from typing import Optional, Protocol
from urllib.parse import quote

from ..observability import Metrics
from ..providers import registry
from ..providers.base import base_url_problem, warn_if_plain_http
from ..providers.openai_compatible import endpoint_url, join_url
from ..settings import Settings
from . import catalog_parsers
from .catalog_http import ModelCatalogError, catalog_get
from .catalogue_cache import CatalogueCache, key_fingerprint
from .runtime_config import RuntimeLlmConfig


class CatalogueClient(Protocol):
    """One provider's list-models call (the catalogue port)."""

    async def __call__(self, base_url: str, api_key: Optional[str],
                       timeout: int, page_size: int,
                       transport) -> list[dict]: ...

GEMINI_MAX_PAGES = 20


def _trim_base(base_url: Optional[str]) -> str:
    return (base_url or "").strip().rstrip("/")


def gemini_native_models_endpoint(base_url: Optional[str]) -> str:
    """Derive ``.../v1beta/models`` from the OpenAI-compatible base."""
    base = _trim_base(base_url)
    if base.endswith("/openai"):
        base = base[: -len("/openai")]
    if base.endswith(("/v1beta", "/v1", "/v1alpha")):
        return base + "/models"
    return base + "/v1beta/models"


async def _list_ollama(base_url: str, api_key: Optional[str],
                       timeout: int, page_size: int,
                       transport) -> list[dict]:
    body = await catalog_get(join_url(base_url, "api/tags"), {},
                             timeout, "Ollama", transport)
    return catalog_parsers.parse_ollama(body)


async def _list_openai_compatible(label: str, base_url: str,
                                  api_key: Optional[str], timeout: int,
                                  page_size: int,
                                  transport) -> list[dict]:
    if not api_key or not api_key.strip():
        raise ModelCatalogError(
            ModelCatalogError.NOT_CONFIGURED,
            f"No {label} API key is configured — set the provider's "
            "API-key environment variable (APISCOPE_LLM_API_KEY only "
            "applies to the selected provider), then try again.")
    body = await catalog_get(
        endpoint_url(base_url, "models"),
        {"Authorization": f"Bearer {api_key}"}, timeout, label, transport)
    return catalog_parsers.parse_openai_compatible(body, label)


async def _list_gemini(base_url: str, api_key: Optional[str],
                       timeout: int, page_size: int,
                       transport) -> list[dict]:
    """Native ``v1beta/models``, key in header, following pagination."""
    if not api_key or not api_key.strip():
        raise ModelCatalogError(
            ModelCatalogError.NOT_CONFIGURED,
            "No Gemini API key is configured — set the GEMINI_API_KEY "
            "environment variable (APISCOPE_LLM_API_KEY only applies "
            "to the selected provider), then try again.")
    endpoint = gemini_native_models_endpoint(base_url)
    headers = {"x-goog-api-key": api_key}
    page_size = max(1, min(1000, page_size))
    # One overall deadline for the whole pagination, not per page.
    deadline = time.monotonic() + max(1, timeout)
    models: list[dict] = []
    seen_ids: set[str] = set()
    seen_tokens: set[str] = set()
    page_token: Optional[str] = None
    for _ in range(GEMINI_MAX_PAGES):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise ModelCatalogError(
                ModelCatalogError.UNREACHABLE,
                "Gemini timed out while listing models — check the "
                "network connection and the configured base URL, then "
                "retry.")
        url = f"{endpoint}?pageSize={page_size}"
        if page_token:
            url += f"&pageToken={quote(page_token, safe='')}"
        body = await catalog_get(url, headers, remaining,
                                 "Gemini", transport)
        page_models, page_token = catalog_parsers.parse_gemini_page(body)
        for model in page_models:
            if model["id"] not in seen_ids:
                seen_ids.add(model["id"])
                models.append(model)
        if len(models) > catalog_parsers.MAX_CATALOGUE_MODELS:
            raise ModelCatalogError(
                ModelCatalogError.UPSTREAM_ERROR,
                "Gemini returned too many models to list safely — "
                "try again shortly.")
        if page_token is None:
            return models
        if page_token in seen_tokens:
            raise ModelCatalogError(
                ModelCatalogError.UPSTREAM_ERROR,
                "Gemini returned a repeating model-list page — "
                "try again shortly.")
        seen_tokens.add(page_token)
    raise ModelCatalogError(
        ModelCatalogError.UPSTREAM_ERROR,
        "Gemini returned too many model pages to list safely — "
        "increase APISCOPE_LLM_MODELS_PAGE_SIZE and try again.")


_CATALOGS = {
    "ollama": _list_ollama,
    "openai": lambda base, key, timeout, size, transport:
        _list_openai_compatible("OpenAI", base, key, timeout, size,
                                transport),
    "groq": lambda base, key, timeout, size, transport:
        _list_openai_compatible("Groq", base, key, timeout, size,
                                transport),
    "gemini": _list_gemini,
}


def same_model(first: Optional[str], second: Optional[str]) -> bool:
    """Model-id equality across provider spellings.

    Gemini's ``models/`` prefix and Ollama's implicit ``:latest`` tag
    are ignored on both sides, so configuring ``llama3.2`` still marks
    the listed ``llama3.2:latest`` (and vice versa).
    """
    if not first or not second:
        return False
    return _normalise_model(first) == _normalise_model(second)


def _normalise_model(model: str) -> str:
    normalised = model.strip().lower()
    if normalised.startswith("models/"):
        normalised = normalised[len("models/"):]
    if normalised.endswith(":latest"):
        normalised = normalised[: -len(":latest")]
    return normalised


class ModelCatalogService:
    def __init__(self, settings: Settings, runtime: RuntimeLlmConfig,
                 transport=None,
                 cache: Optional[CatalogueCache] = None,
                 metrics: Optional[Metrics] = None) -> None:
        self._settings = settings
        self._runtime = runtime
        self._transport = transport
        self._cache = cache if cache is not None else CatalogueCache(
            ttl_seconds=settings.llm_models_cache_ttl_seconds,
            metrics=metrics)

    async def list_models(self, requested_provider: Optional[str],
                          entered_api_key: Optional[str] = None) -> dict:
        settings = self._settings
        runtime = self._runtime
        initial = runtime.initial_sides()

        provider = (requested_provider.strip().lower()
                    if requested_provider and requested_provider.strip()
                    else None)
        if provider is None:
            provider = self._selected_chat_provider()
        definition = registry.definition_for(provider)
        if definition is None:
            raise ModelCatalogError(
                ModelCatalogError.NOT_CONFIGURED,
                f"Unknown LLM provider '{provider}' — use "
                f"{', '.join(registry.provider_names())}.")

        chat_side = provider in (initial.chat.provider,
                                 runtime.effective_chat_side().provider)
        embedding_side = provider in (
            initial.embedding.provider,
            runtime.effective_embedding_side().provider)
        api_key, base_url = self._resolve_key_and_base(
            provider, definition, entered_api_key)
        if definition.api_key_required and api_key is None:
            raise ModelCatalogError(
                ModelCatalogError.NOT_CONFIGURED,
                f"No API key is set for {provider} — enter one in the "
                f"LLM settings, or set {definition.api_key_env_var} "
                "and restart the AI service, then try again. "
                "(APISCOPE_LLM_API_KEY only applies to the selected "
                "provider.)")

        problem = base_url_problem(base_url, provider)
        if problem:
            raise ModelCatalogError(
                ModelCatalogError.NOT_CONFIGURED, problem)
        warn_if_plain_http(base_url, provider, api_key)
        catalog = _CATALOGS[provider]

        async def fetch() -> list[dict]:
            return await catalog(
                base_url, api_key, settings.llm_models_timeout_seconds,
                settings.llm_models_page_size, self._transport)

        if entered_api_key and entered_api_key.strip():
            # An entered key is used for one upstream call only: its
            # result is never cached, so it cannot leak across keys.
            models = await fetch()
        else:
            cache_key = (provider, base_url,
                         key_fingerprint(api_key),
                         settings.llm_models_page_size)
            models = await self._cache.get_or_fetch(cache_key, fetch)

        configured_chat = runtime.configured_chat_model(provider)
        if configured_chat is None and chat_side:
            configured_chat = initial.chat.model
        configured_embedding = runtime.configured_embedding_model(provider)
        if configured_embedding is None and embedding_side:
            configured_embedding = initial.embedding.model

        marked = []
        seen_ids: set[str] = set()
        for model in models or []:
            if not model.get("id") or not str(model["id"]).strip():
                continue
            if model["id"] in seen_ids:
                continue
            seen_ids.add(model["id"])
            marked.append({
                **model,
                "configuredChat": same_model(model["id"], configured_chat),
                "configuredEmbedding": same_model(
                    model["id"], configured_embedding),
            })
        marked.sort(key=lambda m: (0 if m["chat"] else 1 if m["embedding"]
                                   else 2, m["id"].lower()))
        marked = marked[:catalog_parsers.MAX_CATALOGUE_MODELS]
        return {
            "provider": provider,
            "configuredChatModel": configured_chat,
            "configuredEmbeddingModel": configured_embedding,
            "models": marked,
        }

    def _selected_chat_provider(self) -> str:
        provider = self._runtime.effective_chat_side().provider
        if not provider:
            raise ModelCatalogError(
                ModelCatalogError.NOT_CONFIGURED,
                "No LLM provider is selected, so there is no model list "
                "to show. Set APISCOPE_LLM_PROVIDER (for example "
                "gemini) or pass ?provider=gemini with that provider's "
                "API key set.")
        return provider

    def _resolve_key_and_base(self, provider, definition,
                              entered_api_key):
        """(key, base_url) from one source, for this provider only.

        A key is never paired with a base URL configured for a
        different provider: the generic APISCOPE_LLM_* values ride
        along only inside the initial sides of the selected
        provider, which is exactly where they belong.
        """
        settings = self._settings
        runtime = self._runtime
        initial = runtime.initial_sides()
        provider_base = self._first(
            settings.env_value(definition.base_url_env_var),
            definition.default_base_url)
        if entered_api_key and entered_api_key.strip():
            for side in (runtime.effective_chat_side(),
                         runtime.effective_embedding_side(),
                         initial.chat, initial.embedding):
                if side.provider == provider and side.base_url:
                    return entered_api_key.strip(), side.base_url
            return entered_api_key.strip(), provider_base
        override = runtime.model_listing_side(provider)
        if override is not None and (
                override.api_key or not definition.api_key_required):
            return override.api_key, override.base_url or provider_base
        for side in (initial.chat, initial.embedding):
            if side.provider == provider and (
                    side.api_key or not definition.api_key_required):
                return side.api_key, side.base_url or provider_base
        if not definition.api_key_required:
            return None, provider_base
        from_env = settings.env_value(definition.api_key_env_var)
        if from_env:
            return from_env, provider_base
        if provider == settings.llm_provider and settings.llm_api_key:
            return settings.llm_api_key, self._first(
                settings.llm_base_url, provider_base)
        if provider == settings.llm_embedding_provider \
                and settings.llm_embedding_api_key:
            return settings.llm_embedding_api_key, self._first(
                settings.llm_embedding_base_url, provider_base)
        return None, provider_base

    @staticmethod
    def _first(*values: Optional[str]) -> Optional[str]:
        for value in values:
            if value and value.strip():
                return value.strip()
        return None
