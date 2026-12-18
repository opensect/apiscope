"""Model catalogues: parsing, markers, pagination, error mapping."""

from apiscope_ai.llm.catalogs import gemini_native_models_endpoint, \
    same_model


def test_same_model_normalisation():
    assert same_model("llama3.2:latest", "llama3.2")
    assert same_model("llama3.2", "llama3.2:latest")
    assert same_model("models/gemini-x", "gemini-x")
    assert not same_model("llama3.2", "llama3.1")
    assert not same_model(None, "llama3.2")


def test_gemini_endpoint_derivation():
    assert gemini_native_models_endpoint(
        "https://generativelanguage.googleapis.com/v1beta/openai/") == \
        "https://generativelanguage.googleapis.com/v1beta/models"
    assert gemini_native_models_endpoint("https://example.com") == \
        "https://example.com/v1beta/models"


def test_ollama_catalogue_and_configured_markers(make_client, fake):
    client = make_client()  # ollama, llama3.2 + nomic-embed-text
    response = client.get("/internal/v1/models?provider=ollama")
    assert response.status_code == 200
    body = response.json()
    assert body["provider"] == "ollama"
    assert body["configuredChatModel"] == "llama3.2"
    assert body["configuredEmbeddingModel"] == "nomic-embed-text"
    by_id = {model["id"]: model for model in body["models"]}
    # llama3.2 config marks the listed llama3.2:latest.
    assert by_id["llama3.2:latest"]["configuredChat"] is True
    assert by_id["llama3.2:latest"]["chat"] is True
    assert by_id["llama3.2:latest"]["description"] == \
        "llama · 3.2B · Q4_K_M"
    assert by_id["nomic-embed-text:latest"]["configuredEmbedding"] is True
    assert by_id["nomic-embed-text:latest"]["embedding"] is True


def test_models_default_to_configured_provider(make_client):
    client = make_client()
    body = client.get("/internal/v1/models").json()
    assert body["provider"] == "ollama"


def test_gemini_catalogue_pagination_and_key_header(make_client, fake):
    client = make_client(env={"GEMINI_API_KEY": "gemini-secret"})
    response = client.get("/internal/v1/models?provider=gemini")
    assert response.status_code == 200
    body = response.json()
    assert [m["id"] for m in body["models"]] == [
        "gemini-4-hydrogen", "gemini-embedding-001"]
    chat_model = body["models"][0]
    assert chat_model["displayName"] == "Gemini 4 Hydrogen"
    assert chat_model["inputTokenLimit"] == 1000000
    assert chat_model["chat"] is True
    assert body["models"][1]["embedding"] is True
    gemini_requests = [r for r in fake.requests
                       if r.url.path.endswith("/v1beta/models")]
    assert len(gemini_requests) == 2  # both pages followed
    for request in gemini_requests:
        assert request.headers["x-goog-api-key"] == "gemini-secret"
        assert "gemini-secret" not in str(request.url)
    assert "gemini-secret" not in response.text


def test_openai_catalogue_with_entered_key(make_client, fake):
    client = make_client()
    response = client.post("/internal/v1/models", json={
        "provider": "openai", "apiKey": "sk-entered"})
    assert response.status_code == 200
    body = response.json()
    assert [m["id"] for m in body["models"]] == [
        "gpt-4o-mini", "text-embedding-3-small"]
    request = fake.requests[-1]
    assert request.headers["Authorization"] == "Bearer sk-entered"
    assert "sk-entered" not in str(request.url)
    assert "sk-entered" not in response.text
    # Entered key is not stored: a follow-up GET still needs a key.
    follow_up = client.get("/internal/v1/models?provider=openai")
    assert follow_up.status_code == 503
    assert follow_up.json()["kind"] == "llm-not-configured"


def test_catalogue_unknown_provider(make_client):
    client = make_client()
    response = client.get("/internal/v1/models?provider=bogus")
    assert response.status_code == 503
    assert response.json()["kind"] == "llm-not-configured"
    assert "Unknown LLM provider 'bogus'" in response.json()["error"]


def test_catalogue_no_provider_selected(make_client):
    client = make_client(env={"APISCOPE_LLM_PROVIDER": ""})
    response = client.get("/internal/v1/models")
    assert response.status_code == 503
    assert response.json()["kind"] == "llm-not-configured"


def test_catalogue_key_rejected_mapping(make_client, fake):
    client = make_client(env={"GEMINI_API_KEY": "bad"})
    fake.models_status = 403
    response = client.get("/internal/v1/models?provider=gemini")
    assert response.status_code == 502
    assert response.json()["kind"] == "llm-key-rejected"
    assert "bad" not in response.json()["error"].split("key")[0]


def test_catalogue_upstream_error_mapping(make_client, fake):
    client = make_client()
    fake.models_status = 429
    response = client.get("/internal/v1/models?provider=ollama")
    assert response.status_code == 502
    assert response.json()["kind"] == "llm-error"
    assert "rate-limited" in response.json()["error"]
