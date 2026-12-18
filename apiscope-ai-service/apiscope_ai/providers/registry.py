"""Provider registry: definitions in Java registration order.

Order matters: a chat-only provider (Groq) pairs with the first
embedding-capable provider in this list (Ollama).
"""

from __future__ import annotations

from typing import Optional

import httpx

from . import gemini, groq, ollama, openai
from .base import ProviderDefinition, Side
from .ollama import OllamaClient

DEFINITIONS: tuple[ProviderDefinition, ...] = (
    ollama.DEFINITION,
    openai.DEFINITION,
    groq.DEFINITION,
    gemini.DEFINITION,
)

_BY_NAME = {definition.provider: definition for definition in DEFINITIONS}


def definition_for(provider: Optional[str]) -> Optional[ProviderDefinition]:
    return _BY_NAME.get(provider) if provider else None


def provider_names() -> list[str]:
    return [definition.provider for definition in DEFINITIONS]


def embedding_capable_names() -> list[str]:
    return [d.provider for d in DEFINITIONS if d.supports_embedding]


def first_embedding_capable() -> Optional[str]:
    names = embedding_capable_names()
    return names[0] if names else None


def create_client(side: Side, timeout_seconds: int,
                  transport: Optional[httpx.AsyncBaseTransport] = None):
    """Build the chat/embedding client for a resolved side (no network)."""
    if side.provider == "ollama":
        return OllamaClient(side, timeout_seconds, transport)
    if side.provider == "openai":
        return openai.create_client(side, timeout_seconds, transport)
    if side.provider == "groq":
        return groq.create_client(side, timeout_seconds, transport)
    if side.provider == "gemini":
        return gemini.create_client(side, timeout_seconds, transport)
    raise ValueError(f"Unknown LLM provider: {side.provider}")
