"""Environment configuration for the AI service.

Everything operator-tunable comes from environment variables (see
``.env.example`` / README) — no hardcoded hosts, models, keys or limits
in code beyond the documented defaults, which mirror the Java
``apiscope.*`` property defaults this service replaces.
"""

from __future__ import annotations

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
    return max(minimum, min(maximum, value))


def _float_env(env: Mapping[str, str], name: str, default: float) -> float:
    raw = _blank_to_none(env.get(name))
    if raw is None:
        return default
    try:
        return float(raw)
    except ValueError:
        raise ValueError(
            f"{name} must be a number (got a non-numeric value). "
            "Fix the environment variable and restart the AI service."
        ) from None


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

    vector_store_path: str = "./apiscope-vector-store.json"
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
        if not 0.0 <= min_score <= 1.0:
            raise ValueError(
                "APISCOPE_RETRIEVAL_MIN_SCORE must be between 0 and 1. "
                "Fix the environment variable and restart the AI service."
            )
        return cls(
            host=_blank_to_none(source.get("APISCOPE_AI_HOST")) or "127.0.0.1",
            port=_int_env(source, "APISCOPE_AI_PORT", 8765, 1, 65535),
            token=_blank_to_none(source.get("APISCOPE_AI_TOKEN")),
            llm_provider=_normalise_provider(
                source.get("APISCOPE_LLM_PROVIDER")),
            llm_embedding_provider=_normalise_provider(
                source.get("APISCOPE_LLM_EMBEDDING_PROVIDER")),
            llm_chat_model=_blank_to_none(
                source.get("APISCOPE_LLM_CHAT_MODEL")),
            llm_embedding_model=_blank_to_none(
                source.get("APISCOPE_LLM_EMBEDDING_MODEL")),
            llm_api_key=_blank_to_none(source.get("APISCOPE_LLM_API_KEY")),
            llm_embedding_api_key=_blank_to_none(
                source.get("APISCOPE_LLM_EMBEDDING_API_KEY")),
            llm_base_url=_blank_to_none(source.get("APISCOPE_LLM_BASE_URL")),
            llm_embedding_base_url=_blank_to_none(
                source.get("APISCOPE_LLM_EMBEDDING_BASE_URL")),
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
            vector_store_path=_blank_to_none(
                source.get("APISCOPE_VECTOR_STORE_PATH"))
            or "./apiscope-vector-store.json",
            top_k=_int_env(source, "APISCOPE_TOP_K", 5, 1, 50),
            retrieval_candidate_pool_size=_int_env(
                source, "APISCOPE_RETRIEVAL_CANDIDATE_POOL_SIZE", 20, 1, 200),
            retrieval_min_score=min_score,
            system_prompt=_blank_to_none(
                source.get("APISCOPE_SYSTEM_PROMPT")),
            env=dict(source),
        )

    def env_value(self, name: Optional[str]) -> Optional[str]:
        """One raw environment value, blank treated as unset."""
        if not name:
            return None
        return _blank_to_none(self.env.get(name))
