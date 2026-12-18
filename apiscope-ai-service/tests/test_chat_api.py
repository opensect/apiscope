"""Chat + stream + auth + error shapes over HTTP."""

import json

from conftest import make_document, sync_documents, wait_for_state

TOKEN_HEADERS = {"X-APIScope-AI-Token": "test-token"}


def ready_client(make_client, env=None):
    client = make_client(env=env)
    sync_documents(client, [make_document()],
                   headers=TOKEN_HEADERS if env and
                   env.get("APISCOPE_AI_TOKEN") else None)
    wait_for_state(client, "ready",
                   headers=TOKEN_HEADERS if env and
                   env.get("APISCOPE_AI_TOKEN") else None)
    return client


def test_health_minimal_and_unauthenticated(make_client):
    client = make_client(env={"APISCOPE_AI_TOKEN": "test-token"})
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_auth_guard(make_client):
    client = make_client(env={"APISCOPE_AI_TOKEN": "test-token"})
    for headers in ({}, {"X-APIScope-AI-Token": "wrong"}):
        response = client.get("/internal/v1/index", headers=headers)
        assert response.status_code == 401
        assert response.json()["kind"] == "unauthorized"
    assert client.get("/internal/v1/index",
                      headers=TOKEN_HEADERS).status_code == 200
    # Auth beats body validation.
    response = client.post("/internal/v1/chat", json={})
    assert response.status_code == 401


def test_chat_answer_with_sources_and_assumption(make_client):
    client = ready_client(make_client)
    response = client.post("/internal/v1/chat", json={
        "question": "How do I create a payment?", "history": []})
    assert response.status_code == 200
    body = response.json()
    assert "[POST] /api/payments" in body["answer"]
    assert "Assumption:" in body["answer"]
    assert body["sources"] == [{"method": "POST", "path": "/api/payments",
                                 "serviceName": "local"}]


def test_chat_not_found_fallback(make_client):
    client = ready_client(make_client)
    response = client.post("/internal/v1/chat", json={
        "question": "zebra xylophone quasar"})
    assert response.status_code == 200
    assert response.json() == {
        "answer": "I could not find a relevant endpoint for that in "
                  "the scanned APIs. Please check the API Explorer tab.",
        "sources": [],
    }


def test_chat_not_configured_503(make_client):
    client = make_client(env={"APISCOPE_LLM_PROVIDER": ""})
    response = client.post("/internal/v1/chat",
                           json={"question": "How do I pay?"})
    assert response.status_code == 503
    assert response.json()["kind"] == "llm-not-configured"
    assert "APISCOPE_LLM_PROVIDER" in response.json()["error"]


def test_chat_index_not_ready_503(make_client):
    client = make_client()  # ollama configured, nothing indexed
    response = client.post("/internal/v1/chat",
                           json={"question": "How do I create a payment?"})
    assert response.status_code == 503
    assert response.json()["kind"] == "index-not-ready"


def test_chat_llm_error_502(make_client, fake):
    client = ready_client(make_client)
    fake.chat_status = 500
    response = client.post("/internal/v1/chat", json={
        "question": "How do I create a payment?"})
    assert response.status_code == 502
    assert response.json() == {
        "error": "The AI model could not answer right now. Check that "
                 "the LLM provider is reachable and its API key is "
                 "valid, then try again.",
        "kind": "llm-error",
    }


def test_chat_validation_shape(make_client):
    client = make_client()
    for payload in ({"question": "  "}, {"question": "x" * 2001},
                    {"question": "hi", "history": [
                        {"role": "system", "content": "x"}]},
                    {"question": "hi", "history": [
                        {"role": "user", "content": "x"}] * 11}):
        response = client.post("/internal/v1/chat", json=payload)
        assert response.status_code == 400, payload
        assert response.json()["kind"] == "validation"


def test_stream_events_contract(make_client):
    client = ready_client(make_client)
    response = client.post("/internal/v1/chat/stream", json={
        "question": "How do I create a payment?"})
    assert response.status_code == 200
    assert "text/event-stream" in response.headers["content-type"]
    events = parse_sse(response.text)
    assert [name for name, _ in events] == \
        ["sources", "token", "token", "token", "done"]
    assert json.loads(events[0][1]) == [
        {"method": "POST", "path": "/api/payments",
         "serviceName": "local"}]
    assert "".join(data for name, data in events if name == "token") == \
        "Use [POST] /api/payments now."
    assert events[-1][1] == "[DONE]"


def test_stream_error_event(make_client, fake):
    client = ready_client(make_client)
    fake.chat_status = 500
    response = client.post("/internal/v1/chat/stream", json={
        "question": "How do I create a payment?"})
    events = parse_sse(response.text)
    assert events[0][0] == "sources"
    assert events[1][0] == "error"
    assert json.loads(events[1][1])["kind"] == "llm-error"
    assert events[-1] == ("done", "[DONE]")


def test_stream_not_configured_error_event(make_client):
    client = make_client(env={"APISCOPE_LLM_PROVIDER": ""})
    response = client.post("/internal/v1/chat/stream",
                           json={"question": "hi"})
    events = parse_sse(response.text)
    assert events[0] == ("sources", "[]")
    assert json.loads(events[1][1])["kind"] == "llm-not-configured"
    assert events[-1] == ("done", "[DONE]")



def test_chat_serves_previous_index_after_failed_reindex(make_client, fake):
    client = ready_client(make_client)
    fake.embed_status = 500
    response = client.post("/internal/v1/index/reindex")
    assert response.status_code == 202
    status = wait_for_state(client, "failed")
    assert status["documentCount"] == 1  # previous index still searchable
    # Query embedding also fails now: keyword retrieval still answers.
    chat = client.post("/internal/v1/chat", json={
        "question": "How do I create a payment?"})
    assert chat.status_code == 200
    assert "[POST] /api/payments" in chat.json()["answer"]
    stream = client.post("/internal/v1/chat/stream", json={
        "question": "How do I create a payment?"})
    events = parse_sse(stream.text)
    assert events[0][0] == "sources"
    assert events[-1] == ("done", "[DONE]")


def parse_sse(text: str) -> list[tuple[str, str]]:
    events = []
    for block in text.strip().split("\n\n"):
        name, data_lines = "message", []
        for line in block.split("\n"):
            if line.startswith("event: "):
                name = line[len("event: "):]
            elif line.startswith("data: "):
                data_lines.append(line[len("data: "):])
        events.append((name, "\n".join(data_lines)))
    return events
