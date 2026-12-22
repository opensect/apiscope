"""Gemini provider via Google's OpenAI-compatible endpoint.

Key from ``GEMINI_API_KEY``. Chat/embeddings use the
``/v1beta/openai/`` base (Java behaviour); model listing uses the
native ``v1beta/models`` API instead — see ``llm/catalogs.py``.
"""

from __future__ import annotations


from .base import (DEFAULT_MAX_OUTPUT_TOKENS, ProviderDefinition,
                   Side)
from .openai_compatible import OpenAiCompatibleClient

DEFINITION = ProviderDefinition(
    provider="gemini",
    default_chat_model="gemini-4-hydrogen",
    default_embedding_model="gemini-embedding-001",
    default_base_url="https://generativelanguage.googleapis.com/v1beta/openai/",
    api_key_env_var="GEMINI_API_KEY",
    base_url_env_var="GEMINI_BASE_URL",
)


def create_client(side: Side, timeout_seconds: int,
                  transport=None,
                  max_output_tokens: int = DEFAULT_MAX_OUTPUT_TOKENS
                  ) -> OpenAiCompatibleClient:
    # Gemini's OpenAI-compatible streaming does not document
    # stream_options.include_usage; don't send options it may reject.
    return OpenAiCompatibleClient(side, timeout_seconds, transport,
                                  include_stream_usage=False,
                                  max_output_tokens=max_output_tokens)
