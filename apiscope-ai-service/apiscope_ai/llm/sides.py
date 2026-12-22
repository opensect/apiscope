"""Provider selection: environment config → one Side per chat/embedding.

Port of Java ``LlmSettings``:

- Provider unset → that side is unconfigured (plain-English problem,
  never a startup crash).
- Embedding defaults to the chat provider when it supports embeddings;
  a chat-only provider (Groq) pairs with Ollama. Explicitly selecting
  a chat-only embedding provider is a reported problem.
- Keys: chat ``APISCOPE_LLM_API_KEY`` → provider env var; embedding
  ``APISCOPE_LLM_EMBEDDING_API_KEY`` → provider env var → chat key
  only when both sides are the same provider. Never logged/returned.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Optional

from ..providers import registry
from ..providers.base import (ProviderDefinition, Side,
                              base_url_problem,
                              warn_if_plain_http)
from ..settings import Settings


@dataclass(frozen=True)
class LlmSides:
    chat: Side
    embedding: Side


def _first(*values: Optional[str]) -> Optional[str]:
    for value in values:
        if value and value.strip():
            return value.strip()
    return None


def _unknown_provider(env_name: str, value: str) -> str:
    return (f"Invalid {env_name} '{value}' — use "
            f"{', '.join(registry.provider_names())}.")


def _base_url(settings: Settings, definition: ProviderDefinition,
              *generic: Optional[str]) -> str:
    return _first(*generic,
                  settings.env_value(definition.base_url_env_var),
                  definition.default_base_url) or definition.default_base_url


def resolve_sides(settings: Settings) -> LlmSides:
    provider = settings.llm_provider
    embedding_prop = settings.llm_embedding_provider
    return LlmSides(
        chat=_resolve_chat(settings, provider),
        embedding=_resolve_embedding(settings, provider, embedding_prop),
    )


def _resolve_chat(settings: Settings, provider: Optional[str]) -> Side:
    if provider is None:
        return Side(provider=None, model=None, base_url=None,
                    problem="No LLM provider is selected — set "
                            "APISCOPE_LLM_PROVIDER (for example ollama) "
                            "or choose one in the LLM settings. "
                            "AI chat is not configured.")
    definition = registry.definition_for(provider)
    if definition is None:
        return Side(provider=None, model=None, base_url=None,
                    problem=_unknown_provider("APISCOPE_LLM_PROVIDER",
                                              provider)
                    + " AI chat is not configured.")
    api_key = None
    if definition.api_key_required:
        api_key = _first(settings.llm_api_key,
                         settings.env_value(definition.api_key_env_var))
    problem = None
    if definition.api_key_required and api_key is None:
        problem = (f"Chat is not configured — set "
                   f"{definition.api_key_env_var} or APISCOPE_LLM_API_KEY "
                   f"for the '{provider}' provider.")
    base_url = _base_url(settings, definition, settings.llm_base_url)
    problem = problem or base_url_problem(base_url, provider)
    warn_if_plain_http(base_url, provider, api_key)
    return Side(
        provider=provider,
        model=_first(settings.llm_chat_model,
                     definition.default_chat_model),
        base_url=base_url,
        api_key=api_key,
        api_key_required=definition.api_key_required,
        api_key_env_var=definition.api_key_env_var,
        problem=problem,
    )


def _resolve_embedding(settings: Settings, provider: Optional[str],
                       embedding_prop: Optional[str]) -> Side:
    embedding_provider = embedding_prop
    if embedding_provider is None:
        if provider is None:
            return Side(provider=None, model=None, base_url=None,
                        problem="No embedding provider is selected — set "
                                "APISCOPE_LLM_PROVIDER (for example "
                                "ollama) or choose one in the LLM "
                                "settings. Embedding/indexing is not "
                                "configured.")
        chat_definition = registry.definition_for(provider)
        if chat_definition is None:
            return Side(provider=None, model=None, base_url=None,
                        problem=_unknown_provider("APISCOPE_LLM_PROVIDER",
                                                  provider)
                        + " Embedding/indexing is not configured.")
        embedding_provider = (
            provider if chat_definition.supports_embedding
            else registry.first_embedding_capable() or provider)
    definition = registry.definition_for(embedding_provider)
    if definition is None:
        return Side(provider=None, model=None, base_url=None,
                    problem=_unknown_provider(
                        "APISCOPE_LLM_EMBEDDING_PROVIDER", embedding_provider)
                    + " Embedding/indexing is not configured.")
    if not definition.supports_embedding:
        return Side(
            provider=embedding_provider, model=None, base_url=None,
            api_key_env_var=definition.api_key_env_var,
            problem=f"'{embedding_provider}' has no embeddings API — set "
                    f"APISCOPE_LLM_EMBEDDING_PROVIDER to "
                    f"{', '.join(registry.embedding_capable_names())}. "
                    "Embedding/indexing is not configured.")
    api_key = None
    if definition.api_key_required:
        api_key = _first(
            settings.llm_embedding_api_key,
            settings.env_value(definition.api_key_env_var),
            settings.llm_api_key if embedding_provider == provider else None)
    problem = None
    if definition.api_key_required and api_key is None:
        problem = (f"Embedding is not configured — set "
                   f"{definition.api_key_env_var} or "
                   f"APISCOPE_LLM_EMBEDDING_API_KEY for the "
                   f"'{embedding_provider}' embedding provider. "
                   "Indexing/AI search will be unavailable until then.")
    base_url = _base_url(
        settings, definition,
        settings.llm_embedding_base_url,
        settings.llm_base_url if embedding_provider == provider else None)
    problem = problem or base_url_problem(base_url, embedding_provider)
    warn_if_plain_http(base_url, embedding_provider, api_key)
    return Side(
        provider=embedding_provider,
        model=_first(settings.llm_embedding_model,
                     definition.default_embedding_model),
        base_url=base_url,
        api_key=api_key,
        api_key_required=definition.api_key_required,
        api_key_env_var=definition.api_key_env_var,
        problem=problem,
    )
