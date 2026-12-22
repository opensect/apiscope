"""Environment configuration for the AI service.

Everything operator-tunable comes from environment variables (see
``.env.example`` / README) — no hardcoded hosts, models, keys or limits
in code beyond the documented defaults, which mirror the Java
``apiscope.*`` property defaults this service replaces.
"""

from __future__ import annotations

import ipaddress
import math
import os
from dataclasses import dataclass, field
from typing import Mapping, Optional


def _blank_to_none(value: Optional[str]) -> Optional[str]:
    if value is None:
        return None
    trimmed = value.strip()
    return trimmed or None


def _normalise_provider(value: Optional[str]) -> Optional[str]:
    trimmed = _blank_to_none(value)
    return trimmed.lower() if trimmed else None


# Environment string caps mirror the runtime/API caps, so a huge
# env value fails plainly at startup instead of travelling through
# the service (provider 50 / model 200 / API key 4096 as in the
# runtime-config and routes validation).
MAX_ENV_PROVIDER_LENGTH = 50
MAX_ENV_MODEL_LENGTH = 200
MAX_ENV_API_KEY_LENGTH = 4096
MAX_ENV_BASE_URL_LENGTH = 2048
MAX_ENV_TOKEN_LENGTH = 4096
MAX_ENV_HOST_LENGTH = 255
MAX_ENV_PATH_LENGTH = 4096
MAX_ENV_SYSTEM_PROMPT_LENGTH = 20000


def _capped_env(env: Mapping[str, str], name: str,
                maximum: int) -> Optional[str]:
    value = _blank_to_none(env.get(name))
    if value is not None and len(value) > maximum:
        raise ValueError(
            f"{name} is too long (max {maximum} characters). "
            "Fix the environment variable and restart the AI service.")
    return value


def _int_env(env: Mapping[str, str], name: str, default: int,
             minimum: int, maximum: int) -> int:
    raw = _blank_to_none(env.get(name))
    if raw is None:
        return default
    try:
        value = int(raw)
    except ValueError:
        raise ValueError(
            f"{name} must be a whole number (got a non-numeric value). "
            "Fix the environment variable and restart the AI service."
        ) from None
    if not minimum <= value <= maximum:
        raise ValueError(
            f"{name} must be between {minimum} and {maximum} "
            f"(got {value}). Fix the environment variable and "
            "restart the AI service.")
    return value


def _float_env(env: Mapping[str, str], name: str, default: float) -> float:
    raw = _blank_to_none(env.get(name))
    if raw is None:
        return default
    try:
        value = float(raw)
    except ValueError:
        raise ValueError(
            f"{name} must be a number (got a non-numeric value). "
            "Fix the environment variable and restart the AI service."
        ) from None
    if not math.isfinite(value):
        raise ValueError(
            f"{name} must be a finite number. Fix the environment "
            "variable and restart the AI service.")
    return value


def _bool_env(env: Mapping[str, str], name: str, default: bool) -> bool:
    raw = _blank_to_none(env.get(name))
    if raw is None:
        return default
    lowered = raw.lower()
    if lowered in ("true", "1", "yes", "on"):
        return True
    if lowered in ("false", "0", "no", "off"):
        return False
    raise ValueError(
        f"{name} must be true or false. Fix the environment variable "
        "and restart the AI service."
    )



def _parent_pid_env(env: Mapping[str, str]) -> Optional[int]:
    raw = _blank_to_none(env.get("APISCOPE_PARENT_PID"))
    if raw is None:
        return None
    try:
        pid = int(raw)
    except ValueError:
        raise ValueError(
            "APISCOPE_PARENT_PID must be the whole-number process id "
            "of the parent process (or unset for external mode). Fix "
            "the environment variable and restart the AI service."
        ) from None
    if pid <= 1:
        raise ValueError(
            "APISCOPE_PARENT_PID must be greater than 1 (or unset for "
            "external mode). Fix the environment variable and restart "
            "the AI service.")
    return pid


def _parent_poll_seconds(env: Mapping[str, str]) -> float:
    value = _float_env(env, "APISCOPE_PARENT_POLL_SECONDS", 2.0)
    if not 0.1 <= value <= 60.0:
        raise ValueError(
            "APISCOPE_PARENT_POLL_SECONDS must be between 0.1 and 60. "
            "Fix the environment variable and restart the AI service.")
    return value


def is_loopback_host(host: Optional[str]) -> bool:
    """True only for loopback binds (127.0.0.0/8, ::1, localhost)."""
    value = (host or "").strip().strip("[]").lower()
    if value in ("localhost",):
        return True
    try:
        return ipaddress.ip_address(value).is_loopback
    except ValueError:
        return False


def non_loopback_warning(settings: "Settings") -> Optional[str]:
    """Loud startup warning for an unauthenticated non-loopback bind.

    Not a refusal: the Docker image binds 0.0.0.0 inside the container
    and is published on loopback by compose, so refusing would break
    that supported deployment. The warning makes the exposure explicit
    whenever no token protects the internal API.
    """
    if settings.token or is_loopback_host(settings.host):
        return None
    return (
        "WARNING: APISCOPE_AI_HOST is not a loopback address and "
        "APISCOPE_AI_TOKEN is not set, so anyone who can reach this "
        "port can use the internal AI API (including runtime LLM "
        "settings). Set APISCOPE_AI_TOKEN (and the same token in the "
        "Java app), or bind to 127.0.0.1.")


def resolve_vector_db_path(env: Mapping[str, str]) -> str:
    """SQLite vector DB file path.

    ``APISCOPE_SQLITE_VEC_PATH`` wins. Otherwise the legacy
    ``APISCOPE_VECTOR_STORE_PATH`` is honoured: a ``.json`` path
    becomes the same stem with ``.db`` (the old JSON store is not
    migrated; the Java app re-syncs), a ``.db``/``.sqlite`` path is
    used as-is, anything else gets ``.db`` appended.
    """
    explicit = _blank_to_none(env.get("APISCOPE_SQLITE_VEC_PATH"))
    if explicit:
        return explicit
    legacy = _blank_to_none(env.get("APISCOPE_VECTOR_STORE_PATH"))
    if legacy is None:
        return "./apiscope-vector-store.db"
    lowered = legacy.lower()
    if lowered.endswith(".json"):
        return legacy[: -len(".json")] + ".db"
    if lowered.endswith((".db", ".sqlite", ".sqlite3")):
        return legacy
    return legacy + ".db"


@dataclass(frozen=True)
class Settings:
    """Resolved service settings. API keys are masked in ``repr``."""

    host: str = "127.0.0.1"
    port: int = 8765
    token: Optional[str] = field(default=None, repr=False)

    llm_provider: Optional[str] = None
    llm_embedding_provider: Optional[str] = None
    llm_chat_model: Optional[str] = None
    llm_embedding_model: Optional[str] = None
    llm_api_key: Optional[str] = field(default=None, repr=False)
    llm_embedding_api_key: Optional[str] = field(default=None, repr=False)
    llm_base_url: Optional[str] = None
    llm_embedding_base_url: Optional[str] = None
    llm_timeout_seconds: int = 180
    llm_models_timeout_seconds: int = 10
    llm_models_page_size: int = 100
    llm_runtime_config_enabled: bool = True
    llm_usage_max_entries: int = 100

    # SQLite + sqlite-vec vector DB file (see resolve_vector_db_path).
    vector_db_path: str = "./apiscope-vector-store.db"
    max_body_bytes: int = 32 * 1024 * 1024
    llm_max_concurrency: int = 8
    llm_max_connections: int = 20
    llm_models_cache_ttl_seconds: int = 60
    embedding_cache_max_entries: int = 256
    llm_max_response_bytes: int = 8 * 1024 * 1024
    llm_max_stream_line_bytes: int = 1024 * 1024
    llm_max_stream_total_bytes: int = 16 * 1024 * 1024
    vector_db_quarantine_retention: int = 5
    # Production bounds (all operator-tunable, see .env.example):
    # uvicorn connection cap, chat context budget, explicit provider
    # output-token cap, embedding-cache byte budget, quarantine byte
    # cap and the startup index-load wait for chat.
    ai_max_concurrency: int = 64
    chat_context_max_chars: int = 24000
    llm_max_output_tokens: int = 4096
    embedding_cache_max_bytes: int = 16 * 1024 * 1024
    vector_db_quarantine_max_bytes: int = 64 * 1024 * 1024
    index_load_timeout_seconds: int = 30
    parent_pid: Optional[int] = None
    parent_poll_seconds: float = 2.0
    top_k: int = 5
    retrieval_candidate_pool_size: int = 20
    retrieval_min_score: float = 0.15
    system_prompt: Optional[str] = None

    # Raw environment, kept for provider key/base-url lookups
    # (OPENAI_API_KEY, OLLAMA_BASE_URL, ...). Never logged.
    env: Mapping[str, str] = field(default_factory=dict, repr=False)

    @classmethod
    def from_env(cls, env: Optional[Mapping[str, str]] = None) -> "Settings":
        source: Mapping[str, str] = os.environ if env is None else env
        min_score = _float_env(source, "APISCOPE_RETRIEVAL_MIN_SCORE", 0.15)
        for _name in ("OPENAI_API_KEY", "GROQ_API_KEY", "GEMINI_API_KEY"):
            _capped_env(source, _name, MAX_ENV_API_KEY_LENGTH)
        for _name in ("OLLAMA_BASE_URL", "OPENAI_BASE_URL",
                      "GROQ_BASE_URL", "GEMINI_BASE_URL"):
            _capped_env(source, _name, MAX_ENV_BASE_URL_LENGTH)
        for _name in ("APISCOPE_SQLITE_VEC_PATH",
                      "APISCOPE_VECTOR_STORE_PATH"):
            _capped_env(source, _name, MAX_ENV_PATH_LENGTH)
        if not 0.0 <= min_score <= 1.0:
            raise ValueError(
                "APISCOPE_RETRIEVAL_MIN_SCORE must be between 0 and 1. "
                "Fix the environment variable and restart the AI service."
            )
        return cls(
            host=_capped_env(source, "APISCOPE_AI_HOST",
                             MAX_ENV_HOST_LENGTH) or "127.0.0.1",
            port=_int_env(source, "APISCOPE_AI_PORT", 8765, 1, 65535),
            token=_capped_env(source, "APISCOPE_AI_TOKEN",
                              MAX_ENV_TOKEN_LENGTH),
            llm_provider=_normalise_provider(_capped_env(
                source, "APISCOPE_LLM_PROVIDER",
                MAX_ENV_PROVIDER_LENGTH)),
            llm_embedding_provider=_normalise_provider(_capped_env(
                source, "APISCOPE_LLM_EMBEDDING_PROVIDER",
                MAX_ENV_PROVIDER_LENGTH)),
            llm_chat_model=_capped_env(
                source, "APISCOPE_LLM_CHAT_MODEL",
                MAX_ENV_MODEL_LENGTH),
            llm_embedding_model=_capped_env(
                source, "APISCOPE_LLM_EMBEDDING_MODEL",
                MAX_ENV_MODEL_LENGTH),
            llm_api_key=_capped_env(
                source, "APISCOPE_LLM_API_KEY", MAX_ENV_API_KEY_LENGTH),
            llm_embedding_api_key=_capped_env(
                source, "APISCOPE_LLM_EMBEDDING_API_KEY",
                MAX_ENV_API_KEY_LENGTH),
            llm_base_url=_capped_env(
                source, "APISCOPE_LLM_BASE_URL",
                MAX_ENV_BASE_URL_LENGTH),
            llm_embedding_base_url=_capped_env(
                source, "APISCOPE_LLM_EMBEDDING_BASE_URL",
                MAX_ENV_BASE_URL_LENGTH),
            llm_timeout_seconds=_int_env(
                source, "APISCOPE_LLM_TIMEOUT_SECONDS", 180, 1, 600),
            llm_models_timeout_seconds=_int_env(
                source, "APISCOPE_LLM_MODELS_TIMEOUT_SECONDS", 10, 1, 120),
            llm_models_page_size=_int_env(
                source, "APISCOPE_LLM_MODELS_PAGE_SIZE", 100, 1, 1000),
            llm_runtime_config_enabled=_bool_env(
                source, "APISCOPE_LLM_RUNTIME_CONFIG_ENABLED", True),
            llm_usage_max_entries=_int_env(
                source, "APISCOPE_LLM_USAGE_MAX_ENTRIES", 100, 1, 10000),
            vector_db_path=resolve_vector_db_path(source),
            max_body_bytes=_int_env(
                source, "APISCOPE_AI_MAX_BODY_BYTES",
                32 * 1024 * 1024, 1024, 512 * 1024 * 1024),
            llm_max_concurrency=_int_env(
                source, "APISCOPE_LLM_MAX_CONCURRENCY", 8, 1, 64),
            llm_max_connections=_int_env(
                source, "APISCOPE_LLM_MAX_CONNECTIONS", 20, 1, 200),
            llm_models_cache_ttl_seconds=_int_env(
                source, "APISCOPE_LLM_MODELS_CACHE_TTL_SECONDS",
                60, 0, 3600),
            embedding_cache_max_entries=_int_env(
                source, "APISCOPE_EMBEDDING_CACHE_MAX_ENTRIES",
                256, 0, 100000),
            llm_max_response_bytes=_int_env(
                source, "APISCOPE_LLM_MAX_RESPONSE_BYTES",
                8 * 1024 * 1024, 1024, 256 * 1024 * 1024),
            llm_max_stream_line_bytes=_int_env(
                source, "APISCOPE_LLM_MAX_STREAM_LINE_BYTES",
                1024 * 1024, 1024, 64 * 1024 * 1024),
            llm_max_stream_total_bytes=_int_env(
                source, "APISCOPE_LLM_MAX_STREAM_TOTAL_BYTES",
                16 * 1024 * 1024, 1024, 512 * 1024 * 1024),
            vector_db_quarantine_retention=_int_env(
                source, "APISCOPE_VECTOR_DB_QUARANTINE_RETENTION",
                5, 1, 100),
            ai_max_concurrency=_int_env(
                source, "APISCOPE_AI_MAX_CONCURRENCY", 64, 1, 10000),
            chat_context_max_chars=_int_env(
                source, "APISCOPE_CHAT_CONTEXT_MAX_CHARS",
                24000, 1000, 1000000),
            llm_max_output_tokens=_int_env(
                source, "APISCOPE_LLM_MAX_OUTPUT_TOKENS",
                4096, 1, 32768),
            embedding_cache_max_bytes=_int_env(
                source, "APISCOPE_EMBEDDING_CACHE_MAX_BYTES",
                16 * 1024 * 1024, 0, 256 * 1024 * 1024),
            vector_db_quarantine_max_bytes=_int_env(
                source, "APISCOPE_VECTOR_DB_QUARANTINE_MAX_BYTES",
                64 * 1024 * 1024, 0, 1024 * 1024 * 1024),
            index_load_timeout_seconds=_int_env(
                source, "APISCOPE_INDEX_LOAD_TIMEOUT_SECONDS",
                30, 1, 600),
            parent_pid=_parent_pid_env(source),
            parent_poll_seconds=_parent_poll_seconds(source),
            top_k=_int_env(source, "APISCOPE_TOP_K", 5, 1, 50),
            retrieval_candidate_pool_size=_int_env(
                source, "APISCOPE_RETRIEVAL_CANDIDATE_POOL_SIZE", 20, 1, 200),
            retrieval_min_score=min_score,
            system_prompt=_capped_env(
                source, "APISCOPE_SYSTEM_PROMPT",
                MAX_ENV_SYSTEM_PROMPT_LENGTH),
            env=dict(source),
        )

    def env_value(self, name: Optional[str]) -> Optional[str]:
        """One raw environment value, blank treated as unset."""
        if not name:
            return None
        return _blank_to_none(self.env.get(name))
