"""OpenAI provider. Key from ``OPENAI_API_KEY`` (or APISCOPE_LLM_API_KEY)."""

from __future__ import annotations

from typing import Optional

import httpx

from .base import ProviderDefinition, Side
from .openai_compatible import OpenAiCompatibleClient

DEFINITION = ProviderDefinition(
    provider="openai",
    default_chat_model="gpt-4o-mini",
    default_embedding_model="text-embedding-3-small",
    default_base_url="https://api.openai.com/v1",
    api_key_env_var="OPENAI_API_KEY",
    base_url_env_var="OPENAI_BASE_URL",
    label="OpenAI",
)


def create_client(side: Side, timeout_seconds: int,
                  transport: Optional[httpx.AsyncBaseTransport] = None
                  ) -> OpenAiCompatibleClient:
    return OpenAiCompatibleClient(side, timeout_seconds, transport)
