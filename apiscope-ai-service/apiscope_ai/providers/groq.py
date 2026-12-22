"""Groq provider — chat only; it has no embeddings API.

When Groq is the chat provider and no embedding provider is set,
embeddings pair with Ollama (first embedding-capable provider),
exactly as in Java. Key from ``GROQ_API_KEY``.
"""

from __future__ import annotations


from .base import (DEFAULT_MAX_OUTPUT_TOKENS, ProviderDefinition,
                   ProviderError, Side)
from .openai_compatible import OpenAiCompatibleClient

DEFINITION = ProviderDefinition(
    provider="groq",
    default_chat_model="llama-3.3-70b-versatile",
    default_embedding_model=None,
    default_base_url="https://api.groq.com/openai/v1",
    api_key_env_var="GROQ_API_KEY",
    base_url_env_var="GROQ_BASE_URL",
)


class GroqClient(OpenAiCompatibleClient):
    """Chat client; embedding calls fail honestly instead of faking it."""

    async def embed(self, text: str, record_tokens: bool = True,
                    bypass_cache: bool = False):
        raise ProviderError(
            "groq", detail="Groq has no embeddings API")


def create_client(side: Side, timeout_seconds: int,
                  transport=None,
                  max_output_tokens: int = DEFAULT_MAX_OUTPUT_TOKENS
                  ) -> GroqClient:
    return GroqClient(side, timeout_seconds, transport,
                      max_output_tokens=max_output_tokens)
