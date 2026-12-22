"""Env side resolution + runtime config precedence/validation."""

import pytest

from apiscope_ai.llm.runtime_config import LlmConfigError, RuntimeLlmConfig
from apiscope_ai.llm.sides import resolve_sides
from apiscope_ai.llm.usage import UsageRecorder
from apiscope_ai.settings import Settings


def settings(env):
    return Settings.from_env(env)


def test_unset_provider_is_plain_problem_not_crash():
    sides = resolve_sides(settings({}))
    assert sides.chat.provider is None
    assert "APISCOPE_LLM_PROVIDER" in sides.chat.problem
    assert not sides.chat.usable


def test_ollama_defaults():
    sides = resolve_sides(settings({"APISCOPE_LLM_PROVIDER": "ollama"}))
    assert sides.chat.model == "llama3.2"
    assert sides.embedding.provider == "ollama"
    assert sides.embedding.model == "nomic-embed-text"
    assert sides.chat.base_url == "http://localhost:11434"
    assert sides.chat.usable and sides.embedding.usable


def test_groq_pairs_with_ollama_embeddings():
    sides = resolve_sides(settings({
        "APISCOPE_LLM_PROVIDER": "groq", "GROQ_API_KEY": "gsk-x"}))
    assert sides.chat.provider == "groq"
    assert sides.chat.model == "llama-3.3-70b-versatile"
    assert sides.embedding.provider == "ollama"
    assert sides.embedding.model == "nomic-embed-text"


def test_explicit_groq_embedding_is_problem():
    sides = resolve_sides(settings({
        "APISCOPE_LLM_PROVIDER": "ollama",
        "APISCOPE_LLM_EMBEDDING_PROVIDER": "groq"}))
    assert not sides.embedding.usable
    assert "no embeddings API" in sides.embedding.problem


def test_missing_key_problem_names_env_var():
    sides = resolve_sides(settings({"APISCOPE_LLM_PROVIDER": "openai"}))
    assert not sides.chat.usable
    assert "OPENAI_API_KEY" in sides.chat.problem
    assert not sides.chat.api_key_configured


def test_unknown_provider_problem():
    sides = resolve_sides(settings({"APISCOPE_LLM_PROVIDER": "bogus"}))
    assert "Invalid APISCOPE_LLM_PROVIDER 'bogus'" in sides.chat.problem
    assert "ollama, openai, groq, gemini" in sides.chat.problem


def test_key_precedence_and_same_provider_only():
    sides = resolve_sides(settings({
        "APISCOPE_LLM_PROVIDER": "gemini",
        "APISCOPE_LLM_API_KEY": "generic",
        "GEMINI_API_KEY": "env-key",
    }))
    assert sides.chat.api_key == "generic"
    assert sides.embedding.api_key == "env-key"
    sides = resolve_sides(settings({
        "APISCOPE_LLM_PROVIDER": "gemini",
        "APISCOPE_LLM_EMBEDDING_PROVIDER": "openai",
        "APISCOPE_LLM_API_KEY": "gemini-generic",
        "GEMINI_API_KEY": "g",
    }))
    # Chat key must not leak into a different embedding provider.
    assert sides.embedding.api_key is None
    assert "OPENAI_API_KEY" in sides.embedding.problem


def runtime(env=None):
    return RuntimeLlmConfig(
        settings(env or {"APISCOPE_LLM_PROVIDER": "ollama"}),
        UsageRecorder())


def test_runtime_apply_wins_and_clear_reverts():
    config = runtime()
    view = config.apply_chat("openai", None, "sk-entered")
    assert view["provider"] == "openai"
    assert view["model"] == "gpt-4o-mini"
    assert view["source"] == "runtime"
    assert view["apiKeyConfigured"] is True
    assert config.effective_chat_side().provider == "openai"
    cleared = config.clear_chat()
    assert cleared["provider"] == "ollama"
    assert cleared["source"] == "environment"


def test_runtime_blank_key_keeps_env_key():
    config = runtime({"APISCOPE_LLM_PROVIDER": "ollama",
                      "OPENAI_API_KEY": "sk-env"})
    view = config.apply_chat("openai", "gpt-4o", "")
    assert view["apiKeyConfigured"] is True
    side = config.model_listing_side("openai")
    assert side is not None and side.provider == "openai"
    assert config.model_listing_side("gemini") is None


def test_runtime_invalid_input_changes_nothing():
    config = runtime()
    config.apply_chat("ollama", "llama3.1", None)
    for args in [("bogus", None, None), ("openai", None, None),
                 ("ollama", "bad model", None),
                 ("ollama", "x" * 201, None), (None, None, None)]:
        with pytest.raises(LlmConfigError) as raised:
            config.apply_chat(*args)
        assert raised.value.kind == "llm-config"
        assert raised.value.status == 400
    assert config.effective_chat_side().model == "llama3.1"
    with pytest.raises(LlmConfigError):
        config.apply_embedding("groq", None, "gsk-x")
    assert config.effective_embedding_side().provider == "ollama"


def test_runtime_disabled_is_403():
    config = runtime({"APISCOPE_LLM_PROVIDER": "ollama",
                      "APISCOPE_LLM_RUNTIME_CONFIG_ENABLED": "false"})
    with pytest.raises(LlmConfigError) as raised:
        config.apply_chat("ollama", None, None)
    assert raised.value.status == 403
    assert config.view()["runtimeConfigEnabled"] is False


def test_config_view_shape_and_no_key_leak():
    config = runtime({"APISCOPE_LLM_PROVIDER": "openai",
                      "OPENAI_API_KEY": "sk-secret-value"})
    view = config.view()
    assert set(view) == {"runtimeConfigEnabled", "chat", "embedding",
                         "providers"}
    assert set(view["chat"]) == {
        "provider", "model", "apiKeyRequired", "apiKeyConfigured",
        "configured", "source", "problem"}
    assert [p["provider"] for p in view["providers"]] == [
        "ollama", "openai", "groq", "gemini"]
    assert "sk-secret-value" not in str(view)
