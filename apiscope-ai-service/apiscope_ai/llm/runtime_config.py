"""Runtime LLM configuration set from the UI, layered above env config.

Port of Java ``RuntimeLlmConfig``: a runtime override (provider /
model / API key per chat and embedding side) wins until cleared or
the service restarts; clearing reverts to environment configuration.
Keys live in memory only — never written to disk, never logged, never
returned (only ``apiKeyConfigured`` booleans leave this module, plus
the internal model-listing lookup). Applying builds the new client
first and swaps only on success, so invalid input changes nothing.
Chat and embedding overrides are independent: changing chat never
rebuilds embeddings; changing embeddings is reported to the caller so
it can trigger a reindex.
"""

from __future__ import annotations

import threading
from typing import Callable, Optional

from ..errors import ApiError
from ..providers import registry
from ..providers.base import Side, base_url_problem, warn_if_plain_http
from ..settings import Settings
from .embedding_cache import (CachingEmbeddingClient, EmbeddingCache,
                              identity_fingerprint)
from .sides import LlmSides, resolve_sides
from .usage import (UsageRecorder, UsageRecordingChatClient,
                    UsageRecordingEmbeddingClient)

MAX_MODEL_LENGTH = 200
MAX_API_KEY_LENGTH = 4096


class LlmConfigError(ApiError):
    """Validation/apply failure: plain English, kind ``llm-config``."""

    def __init__(self, status: int, message: str) -> None:
        super().__init__(status, message, "llm-config")


def _blank_to_none(value: Optional[str]) -> Optional[str]:
    if value is None:
        return None
    trimmed = value.strip()
    return trimmed or None


def _first(*values: Optional[str]) -> Optional[str]:
    for value in values:
        cleaned = _blank_to_none(value)
        if cleaned:
            return cleaned
    return None


class RuntimeLlmConfig:
    def __init__(self, settings: Settings, recorder: UsageRecorder,
                 transport=None,
                 client_factory: Optional[Callable] = None,
                 embedding_cache: Optional[EmbeddingCache] = None
                 ) -> None:
        self._settings = settings
        self._recorder = recorder
        # Shared HttpPort in production; raw httpx transport in tests.
        self._transport = transport
        self._embedding_cache = embedding_cache if embedding_cache is not None else EmbeddingCache(
            max_entries=settings.embedding_cache_max_entries,
            max_bytes=settings.embedding_cache_max_bytes)
        self._client_factory = client_factory or registry.create_client
        self._initial: LlmSides = resolve_sides(settings)
        self._lock = threading.Lock()
        self._chat_override: Optional[tuple[Side, object]] = None
        self._embedding_override: Optional[tuple[Side, object]] = None
        self._initial_chat_client = self._build_chat(self._initial.chat)
        self._initial_embedding_client = self._build_embedding(
            self._initial.embedding)

    # -- client construction (no network) -------------------------------

    def _build_chat(self, side: Side):
        if not side.usable:
            return None
        client = self._client_factory(
            side, self._settings.llm_timeout_seconds, self._transport,
            max_output_tokens=self._settings.llm_max_output_tokens)
        return UsageRecordingChatClient(client, self._recorder)

    def _build_embedding(self, side: Side):
        if not side.usable:
            return None
        client = self._client_factory(
            side, self._settings.llm_timeout_seconds, self._transport,
            max_output_tokens=self._settings.llm_max_output_tokens)
        recording = UsageRecordingEmbeddingClient(client, self._recorder)
        # Cache outside usage recording: hits make no provider call
        # and record no usage. Identity includes provider/model/base
        # URL and a hash of the key, so runtime swaps never cross.
        identity = identity_fingerprint(
            side.provider, side.model, side.base_url, side.api_key)
        return CachingEmbeddingClient(recording, self._embedding_cache,
                                      identity)

    # -- effective state --------------------------------------------------

    @property
    def runtime_config_enabled(self) -> bool:
        return self._settings.llm_runtime_config_enabled

    def _chat_side_locked(self) -> Side:
        return (self._chat_override[0] if self._chat_override
                else self._initial.chat)

    def _embedding_side_locked(self) -> Side:
        return (self._embedding_override[0]
                if self._embedding_override
                else self._initial.embedding)

    def effective_chat_side(self) -> Side:
        with self._lock:
            return self._chat_side_locked()

    def effective_embedding_side(self) -> Side:
        with self._lock:
            return self._embedding_side_locked()

    def chat_client(self):
        """Effective chat client, or None when chat is not configured."""
        with self._lock:
            return (self._chat_override[1] if self._chat_override
                    else self._initial_chat_client)

    def embedding_client(self):
        with self._lock:
            return (self._embedding_override[1]
                    if self._embedding_override
                    else self._initial_embedding_client)

    def embedding_snapshot(self):
        """(side, client) read atomically, so the identity a caller
        checks is the identity of the client it will embed with —
        even if a runtime apply lands in between."""
        with self._lock:
            if self._embedding_override:
                return self._embedding_override
            return self._initial.embedding, \
                self._initial_embedding_client

    def chat_snapshot(self):
        with self._lock:
            if self._chat_override:
                return self._chat_override
            return self._initial.chat, self._initial_chat_client

    def chat_configured(self) -> bool:
        return self.chat_client() is not None

    def embedding_configured(self) -> bool:
        return self.embedding_client() is not None

    def embedding_identity(self) -> str:
        return self.effective_embedding_side().identity()

    def embedding_problem(self) -> Optional[str]:
        if self.embedding_configured():
            return None
        problem = self._initial.embedding.problem
        if problem:
            return problem
        return ("No embedding model is configured — set one in the LLM "
                "settings (gear icon) or via APISCOPE_LLM_PROVIDER / "
                "APISCOPE_LLM_EMBEDDING_PROVIDER, then reindex. "
                "AI Chat has no endpoint knowledge until then.")

    def chat_problem(self) -> Optional[str]:
        if self.chat_configured():
            return None
        return self._initial.chat.problem

    # -- views (never carry a key value) ----------------------------------

    def view(self) -> dict:
        return {
            "runtimeConfigEnabled": self.runtime_config_enabled,
            "chat": self._side_view(self.effective_chat_side(),
                                    self._chat_override is not None,
                                    self.chat_configured()),
            "embedding": self._side_view(
                self.effective_embedding_side(),
                self._embedding_override is not None,
                self.embedding_configured()),
            "providers": [self._provider_option(d)
                          for d in registry.DEFINITIONS],
        }

    @staticmethod
    def _provider_option(definition) -> dict:
        return {
            "provider": definition.provider,
            "supportsEmbedding": definition.supports_embedding,
            "apiKeyRequired": definition.api_key_required,
            "apiKeyEnvVar": definition.api_key_env_var,
            "defaultChatModel": definition.default_chat_model,
            "defaultEmbeddingModel": definition.default_embedding_model,
            # Every provider client is built into this service.
            "clientAvailable": True,
            "dependency": "built-in",
        }

    @staticmethod
    def _side_view(side: Side, runtime_override: bool,
                   configured: bool) -> dict:
        return {
            "provider": side.provider,
            "model": side.model,
            "apiKeyRequired": side.api_key_required,
            "apiKeyConfigured": side.api_key_configured,
            "configured": configured,
            "source": ("runtime" if runtime_override
                       else "environment" if side.provider else "none"),
            "problem": side.problem,
        }

    def index_side_view(self, side: Side, runtime_override: bool) -> dict:
        """Compact side view for ``GET /internal/v1/index``."""
        return {
            "provider": side.provider,
            "model": side.model,
            # Usable = selected with no problem (key present, and for
            # embeddings a provider that actually has an embeddings API).
            "configured": side.usable,
            # Providers that need no key (Ollama) report true: there is
            # no missing key to fix.
            "keyConfigured": side.provider is not None and (
                side.api_key_configured or not side.api_key_required),
            "source": ("runtime" if runtime_override
                       else "environment" if side.provider else "none"),
        }

    def chat_index_view(self) -> dict:
        return self.index_side_view(self.effective_chat_side(),
                                    self._chat_override is not None)

    def embedding_index_view(self) -> dict:
        return self.index_side_view(self.effective_embedding_side(),
                                    self._embedding_override is not None)

    # -- apply / clear ------------------------------------------------------

    def apply_chat(self, provider: Optional[str], model: Optional[str],
                   api_key: Optional[str]) -> dict:
        with self._lock:
            self._require_enabled()
            side = self._resolve_side("chat", provider, model, api_key)
            try:
                client = self._build_chat(side)
            except Exception:
                raise LlmConfigError(
                    400,
                    f"Could not create the '{side.provider}' chat client. "
                    "Check the model name and try again; nothing was "
                    "changed.") from None
            if client is None:
                raise LlmConfigError(
                    400,
                    f"Could not create the '{side.provider}' chat client; "
                    "nothing was changed.")
            self._chat_override = (side, client)
            return self._side_view(side, True, True)

    def apply_embedding(self, provider: Optional[str],
                        model: Optional[str],
                        api_key: Optional[str]) -> dict:
        """Caller must trigger a reindex afterwards (vectors change)."""
        with self._lock:
            self._require_enabled()
            side = self._resolve_side("embedding", provider, model, api_key)
            try:
                client = self._build_embedding(side)
            except Exception:
                raise LlmConfigError(
                    400,
                    f"Could not create the '{side.provider}' embedding "
                    "client. Check the model name and try again; nothing "
                    "was changed.") from None
            if client is None:
                raise LlmConfigError(
                    400,
                    f"Could not create the '{side.provider}' embedding "
                    "client; nothing was changed.")
            self._embedding_override = (side, client)
            return self._side_view(side, True, True)

    def clear_chat(self) -> dict:
        with self._lock:
            self._require_enabled()
            self._chat_override = None
            return self._side_view(
                self._chat_side_locked(), False,
                self._initial_chat_client is not None)

    def clear_embedding(self) -> dict:
        """Caller must trigger a reindex afterwards."""
        with self._lock:
            self._require_enabled()
            self._embedding_override = None
            return self._side_view(
                self._embedding_side_locked(), False,
                self._initial_embedding_client is not None)

    # -- model listing support (keys never leave the service) -------------

    def model_listing_side(self, provider: str) -> Optional[Side]:
        """Runtime-override side for exactly this provider, or None.

        The whole side (key + base URL as a pair) is returned so a
        catalogue call can never pair one provider's key with
        another provider's host.
        """
        with self._lock:
            for override in (self._chat_override,
                             self._embedding_override):
                if override and override[0].provider == provider:
                    return override[0]
            return None

    def configured_chat_model(self, provider: str) -> Optional[str]:
        side = self.effective_chat_side()
        return side.model if side.provider == provider else None

    def configured_embedding_model(self, provider: str) -> Optional[str]:
        side = self.effective_embedding_side()
        return side.model if side.provider == provider else None

    def initial_sides(self) -> LlmSides:
        return self._initial

    # -- resolution helpers -------------------------------------------------

    def _require_enabled(self) -> None:
        if not self.runtime_config_enabled:
            raise LlmConfigError(
                403,
                "Runtime LLM configuration is disabled "
                "(APISCOPE_LLM_RUNTIME_CONFIG_ENABLED=false). Configure "
                "the LLM via environment variables and restart the AI "
                "service instead; nothing was changed.")

    def _resolve_side(self, capability: str, provider_input: Optional[str],
                      model_input: Optional[str],
                      api_key_input: Optional[str]) -> Side:
        provider = _blank_to_none(provider_input)
        provider = provider.lower() if provider else None
        names = ", ".join(registry.provider_names())
        if not provider:
            raise LlmConfigError(
                400, f"Choose a {capability} provider — use {names}.")
        definition = registry.definition_for(provider)
        if definition is None:
            raise LlmConfigError(
                400,
                f"Unknown LLM provider '{provider}' — use {names}. "
                "Nothing was changed.")
        embedding = capability == "embedding"
        if embedding and not definition.supports_embedding:
            raise LlmConfigError(
                400,
                f"'{provider}' has no embeddings API — choose "
                f"{', '.join(registry.embedding_capable_names())} for "
                "embeddings. Nothing was changed.")
        model = _blank_to_none(model_input)
        if model is not None and any(
                ch.isspace() or ord(ch) < 0x20 or ord(ch) == 0x7F
                for ch in model):
            raise LlmConfigError(
                400,
                "The model name contains spaces or control characters — "
                "paste the exact model id. Nothing was changed.")
        if model is not None and len(model) > MAX_MODEL_LENGTH:
            raise LlmConfigError(
                400,
                f"The model name is too long (max {MAX_MODEL_LENGTH} "
                "characters). Nothing was changed.")
        if model is None:
            model = (definition.default_embedding_model if embedding
                     else definition.default_chat_model)
        entered_key = _blank_to_none(api_key_input)
        if entered_key is not None and len(entered_key) > MAX_API_KEY_LENGTH:
            raise LlmConfigError(
                400,
                "The API key is too long. Check you pasted only the key; "
                "nothing was changed.")
        api_key = None
        if definition.api_key_required:
            api_key = _first(
                entered_key,
                self._settings.env_value(definition.api_key_env_var),
                self._configured_key_for(capability, provider))
            if api_key is None:
                raise LlmConfigError(
                    400,
                    f"An API key is required for '{provider}' — enter one "
                    f"above, or set {definition.api_key_env_var} in the "
                    "environment. Nothing was changed.")
        base_url = self._base_url_for(capability, provider, definition)
        problem = base_url_problem(base_url, provider)
        if problem:
            raise LlmConfigError(
                400, problem + " Nothing was changed.")
        warn_if_plain_http(base_url, provider, api_key)
        return Side(
            provider=provider,
            model=model,
            base_url=base_url,
            api_key=api_key,
            api_key_required=definition.api_key_required,
            api_key_env_var=definition.api_key_env_var,
            problem=None,
        )

    def _configured_key_for(self, capability: str,
                            provider: str) -> Optional[str]:
        """Env-configured key for this same provider/side, else None.

        A key configured for a different provider is never reused.
        """
        settings = self._settings
        if capability == "chat":
            return (settings.llm_api_key
                    if provider == settings.llm_provider else None)
        embedding_matches = (
            provider == settings.llm_embedding_provider
            or (settings.llm_embedding_provider is None
                and provider == settings.llm_provider))
        if embedding_matches and settings.llm_embedding_api_key:
            return settings.llm_embedding_api_key
        return (settings.llm_api_key
                if provider == settings.llm_provider else None)

    def _base_url_for(self, capability: str, provider: str,
                      definition) -> str:
        settings = self._settings
        generic = None
        if capability == "embedding" and \
                provider == settings.llm_embedding_provider:
            generic = settings.llm_embedding_base_url
        if generic is None and provider == settings.llm_provider:
            generic = settings.llm_base_url
        return _first(generic,
                      settings.env_value(definition.base_url_env_var),
                      definition.default_base_url) \
            or definition.default_base_url
