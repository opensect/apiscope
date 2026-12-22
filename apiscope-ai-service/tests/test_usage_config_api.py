"""Usage counting/reset/caps + config API reindex trigger."""

from apiscope_ai.llm.usage import UsageRecorder
from apiscope_ai.providers.base import Tokens
from conftest import make_document, sync_documents, wait_for_state


def test_usage_recorder_tokens_honesty_and_cap():
    recorder = UsageRecorder(max_entries=2)
    recorder.record_success("ollama", "llama3.2", "chat",
                            Tokens(prompt=10, completion=5, total=15))
    recorder.record_success("ollama", "llama3.2", "chat", None)
    recorder.record_error("ollama", "llama3.2", "chat")
    recorder.record_success("openai", "gpt-4o-mini", "chat", None)
    recorder.record_success("groq", "llama", "chat", None)  # overflow
    snapshot = recorder.snapshot()
    assert snapshot["since"]
    by_provider = {entry["provider"]: entry
                   for entry in snapshot["entries"]}
    ollama = by_provider["ollama"]
    assert ollama["requests"] == 3
    assert ollama["successes"] == 2
    assert ollama["errors"] == 1
    assert ollama["tokenReports"] == 1
    assert ollama["promptTokens"] == 10
    # Total entries never exceed max_entries: openai folds into
    # "other" together with groq.
    assert len(snapshot["entries"]) == 2
    assert by_provider["other"]["requests"] == 2
    assert by_provider["other"]["promptTokens"] is None
    recorder.reset()
    assert recorder.snapshot()["entries"] == []


def test_usage_over_http_counts_chat_and_embedding(make_client):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    client.post("/internal/v1/chat",
                json={"question": "How do I create a payment?"})
    usage = client.get("/internal/v1/usage").json()
    entries = {(e["capability"], e["model"]): e
               for e in usage["entries"]}
    chat = entries[("chat", "llama3.2")]
    assert chat["requests"] == 1 and chat["successes"] == 1
    assert chat["promptTokens"] == 11
    embedding = entries[("embedding", "nomic-embed-text")]
    # Document embed + query embed; Ollama reports no embed tokens.
    assert embedding["requests"] == 2
    assert embedding["tokenReports"] == 0
    assert embedding["promptTokens"] is None

    reset = client.post("/internal/v1/usage/reset").json()
    assert reset["message"] == "LLM usage counters cleared."
    assert reset["usage"]["entries"] == []


def test_config_api_apply_clear_and_reindex_trigger(make_client, fake):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    embeds = fake.count("/api/embed")

    response = client.post("/internal/v1/config/embedding", json={
        "provider": "ollama", "model": "mxbai-embed-large"})
    assert response.status_code == 200
    body = response.json()
    assert body["reindexTriggered"] is True
    assert body["side"]["model"] == "mxbai-embed-large"
    assert body["side"]["source"] == "runtime"
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") > embeds  # re-embedded

    config = client.get("/internal/v1/config").json()
    assert config["embedding"]["model"] == "mxbai-embed-large"

    cleared = client.post("/internal/v1/config/embedding/clear").json()
    assert cleared["reindexTriggered"] is True
    assert cleared["side"]["model"] == "nomic-embed-text"
    wait_for_state(client, "ready")

    chat = client.post("/internal/v1/config/chat", json={
        "provider": "ollama", "model": "llama3.1"}).json()
    assert "reindexTriggered" not in chat
    assert chat["side"]["model"] == "llama3.1"


def test_config_api_invalid_changes_nothing(make_client):
    client = make_client()
    response = client.post("/internal/v1/config/chat", json={
        "provider": "openai"})  # no key anywhere
    assert response.status_code == 400
    assert response.json()["kind"] == "llm-config"
    config = client.get("/internal/v1/config").json()
    assert config["chat"]["provider"] == "ollama"
    assert config["chat"]["source"] == "environment"


def test_config_api_key_never_echoed(make_client):
    client = make_client()
    response = client.post("/internal/v1/config/chat", json={
        "provider": "openai", "apiKey": "sk-top-secret"})
    assert response.status_code == 200
    assert "sk-top-secret" not in response.text
    assert "sk-top-secret" not in \
        client.get("/internal/v1/config").text
    assert "sk-top-secret" not in \
        client.get("/internal/v1/index").text
