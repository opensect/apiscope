"""Shared test helpers: stubbed provider transport, app factory.

The ASGI test client below is deliberately tiny (no framework test
client): it runs the app on a background event-loop thread, drives
lifespan startup/shutdown, and collects each response whole.
"""

from __future__ import annotations

import asyncio
import json
import threading
import time
from urllib.parse import urlsplit

import httpx
import pytest

from apiscope_ai.main import create_app
from apiscope_ai.settings import Settings


class AsgiResponse:
    def __init__(self, status_code: int, headers: dict, body: bytes):
        self.status_code = status_code
        self.headers = headers  # lower-cased names
        self.content = body

    @property
    def text(self) -> str:
        return self.content.decode("utf-8", "replace")

    def json(self):
        return json.loads(self.text)


class AsgiTestClient:
    """Sync client over the ASGI app, lifespan included."""

    def __init__(self, app) -> None:
        self.app = app
        self._lifespan_started = threading.Event()
        self._lifespan_stopped = threading.Event()
        self._loop = asyncio.new_event_loop()
        self._thread = threading.Thread(
            target=self._run_loop, name="asgi-test-client", daemon=True)
        self._lifespan_queue: asyncio.Queue | None = None
        self._lifespan_task = None
        self._closed = False

    def _run_loop(self) -> None:
        asyncio.set_event_loop(self._loop)
        self._loop.run_forever()

    def __enter__(self) -> "AsgiTestClient":
        self._thread.start()
        future = asyncio.run_coroutine_threadsafe(
            self._start_lifespan(), self._loop)
        future.result(timeout=10)
        return self

    async def _start_lifespan(self) -> None:
        self._lifespan_queue = asyncio.Queue()
        self._lifespan_task = asyncio.ensure_future(
            self.app({"type": "lifespan"}, self._lifespan_queue.get,
                     self._lifespan_send))
        await self._lifespan_queue.put({"type": "lifespan.startup"})
        while not self._lifespan_started.is_set():
            await asyncio.sleep(0.001)

    async def _lifespan_send(self, message) -> None:
        if message["type"] in ("lifespan.startup.complete",
                               "lifespan.startup.failed"):
            self._lifespan_started.set()
        elif message["type"] == "lifespan.shutdown.complete":
            self._lifespan_stopped.set()

    def __exit__(self, *exc) -> None:
        self.close()

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        future = asyncio.run_coroutine_threadsafe(
            self._stop_lifespan(), self._loop)
        future.result(timeout=10)
        self._loop.call_soon_threadsafe(self._loop.stop)
        self._thread.join(timeout=5)

    async def _stop_lifespan(self) -> None:
        await self._lifespan_queue.put({"type": "lifespan.shutdown"})
        while not self._lifespan_stopped.is_set():
            await asyncio.sleep(0.001)
        await self._lifespan_task

    def get(self, url: str, headers: dict | None = None) -> AsgiResponse:
        return self.request("GET", url, headers=headers)

    def post(self, url: str, json=None, headers: dict | None = None,
             content: bytes | None = None) -> AsgiResponse:
        body = content
        merged = dict(headers or {})
        if json is not None:
            body = json_module_dumps(json)
            merged.setdefault("Content-Type", "application/json")
        return self.request("POST", url, headers=merged, body=body)

    def request(self, method: str, url: str,
                headers: dict | None = None,
                body: bytes | None = None) -> AsgiResponse:
        future = asyncio.run_coroutine_threadsafe(
            self._request(method, url, headers or {}, body or b""),
            self._loop)
        return future.result(timeout=30)

    async def _request(self, method, url, headers, body):
        split = urlsplit(url)
        scope = {
            "type": "http", "method": method, "path": split.path,
            "query_string": split.query.encode(),
            "headers": [(name.lower().encode(), value.encode())
                        for name, value in headers.items()],
        }
        sent: list[dict] = []
        delivered = False

        async def receive():
            nonlocal delivered
            if not delivered:
                delivered = True
                return {"type": "http.request", "body": body}
            return {"type": "http.disconnect"}

        async def send(message):
            sent.append(message)

        await self.app(scope, receive, send)
        status = 500
        response_headers: dict[str, str] = {}
        chunks: list[bytes] = []
        for message in sent:
            if message["type"] == "http.response.start":
                status = message["status"]
                response_headers = {
                    name.decode().lower(): value.decode()
                    for name, value in message.get("headers", [])}
            elif message["type"] == "http.response.body":
                chunks.append(message.get("body", b""))
        return AsgiResponse(status, response_headers, b"".join(chunks))


def json_module_dumps(value) -> bytes:
    return json.dumps(value).encode()


# Backwards-compatible name for helpers below.
TestClient = AsgiTestClient

VOCAB = ["payment", "user", "order", "delete", "create", "refund",
         "invoice", "product"]


def fake_vector(text: str) -> list[float]:
    lowered = text.lower()
    return [float(lowered.count(word)) for word in VOCAB]


class FakeProvider:
    """One stub transport answering Ollama + OpenAI-compatible calls."""

    def __init__(self) -> None:
        self.requests: list[httpx.Request] = []
        self.chat_text = ("Use [POST] /api/payments to create a payment.\n"
                          "Assumption: amounts are in the smallest "
                          "currency unit.")
        self.chat_status = 200
        self.embed_status = 200
        self.stream_tokens = ["Use ", "[POST] /api/payments", " now."]
        self.mock_text = json.dumps({
            "pathParams": {"id": "pay_123"},
            "queryParams": {"verbose": "true"},
            "headers": {"Content-Type": "application/json",
                        "Authorization": "Bearer real-looking-secret",
                        "X-Forwarded-For": "1.2.3.4"},
            "body": {"amount": 2599, "currency": "INR",
                     "password": "hunter2", "tokenCount": 3,
                     "extra": "dropped"},
        })
        self.ollama_tags = {"models": [
            {"name": "llama3.2:latest",
             "details": {"family": "llama", "parameter_size": "3.2B",
                         "quantization_level": "Q4_K_M"}},
            {"name": "nomic-embed-text:latest", "details": {}},
        ]}
        self.openai_models = {"data": [{"id": "gpt-4o-mini"},
                                       {"id": "text-embedding-3-small"}]}
        self.gemini_pages = [
            {"models": [{
                "name": "models/gemini-4-hydrogen",
                "displayName": "Gemini 4 Hydrogen",
                "description": "chat model",
                "inputTokenLimit": 1000000,
                "outputTokenLimit": 8192,
                "supportedGenerationMethods": ["generateContent"],
            }], "nextPageToken": "page-2"},
            {"models": [{
                "name": "models/gemini-embedding-001",
                "supportedGenerationMethods": ["embedContent"],
            }]},
        ]
        self.models_status = 200

    @property
    def transport(self) -> httpx.MockTransport:
        return httpx.MockTransport(self._handle)

    def _handle(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        path = request.url.path
        if path.endswith("/api/chat"):
            return self._ollama_chat(request)
        if path.endswith("/api/embed"):
            if self.embed_status != 200:
                return httpx.Response(self.embed_status,
                                      json={"error": "down"})
            payload = json.loads(request.content)
            return httpx.Response(200, json={
                "embeddings": [fake_vector(payload["input"])]})
        if path.endswith("/api/tags"):
            if self.models_status != 200:
                return httpx.Response(self.models_status, json={})
            return httpx.Response(200, json=self.ollama_tags)
        if path.endswith("/chat/completions"):
            return self._openai_chat(request)
        if path.endswith("/embeddings"):
            if self.embed_status != 200:
                return httpx.Response(self.embed_status,
                                      json={"error": {"message": "down"}})
            payload = json.loads(request.content)
            return httpx.Response(200, json={
                "data": [{"embedding": fake_vector(payload["input"])}],
                "usage": {"prompt_tokens": 7, "total_tokens": 7},
            })
        if path.endswith("/v1beta/models"):
            if self.models_status != 200:
                return httpx.Response(self.models_status, json={})
            token = request.url.params.get("pageToken")
            page = self.gemini_pages[1] if token == "page-2" \
                else self.gemini_pages[0]
            return httpx.Response(200, json=page)
        if path.endswith("/models"):
            if self.models_status != 200:
                return httpx.Response(self.models_status, json={})
            return httpx.Response(200, json=self.openai_models)
        return httpx.Response(404, json={"error": "unknown path"})

    def _answer_for(self, payload: dict) -> str:
        text = json.dumps(payload)
        if "Generate mock input values" in text:
            return self.mock_text
        return self.chat_text

    def _ollama_chat(self, request: httpx.Request) -> httpx.Response:
        if self.chat_status != 200:
            return httpx.Response(self.chat_status,
                                  json={"error": "model missing"})
        payload = json.loads(request.content)
        if payload.get("stream"):
            lines = [json.dumps({"message": {"content": token},
                                 "done": False})
                     for token in self.stream_tokens]
            lines.append(json.dumps({
                "message": {"content": ""}, "done": True,
                "prompt_eval_count": 11, "eval_count": 5}))
            return httpx.Response(
                200, content="\n".join(lines) + "\n",
                headers={"Content-Type": "application/x-ndjson"})
        return httpx.Response(200, json={
            "message": {"role": "assistant",
                        "content": self._answer_for(payload)},
            "prompt_eval_count": 11, "eval_count": 5,
        })

    def _openai_chat(self, request: httpx.Request) -> httpx.Response:
        if self.chat_status != 200:
            return httpx.Response(
                self.chat_status,
                json={"error": {"message": "bad key hint"}})
        payload = json.loads(request.content)
        if payload.get("stream"):
            chunks = [
                "data: " + json.dumps({"choices": [{
                    "delta": {"content": token}}]})
                for token in self.stream_tokens
            ]
            chunks.append("data: " + json.dumps({
                "choices": [],
                "usage": {"prompt_tokens": 11, "completion_tokens": 5,
                          "total_tokens": 16}}))
            chunks.append("data: [DONE]")
            return httpx.Response(
                200, content="\n\n".join(chunks) + "\n\n",
                headers={"Content-Type": "text/event-stream"})
        return httpx.Response(200, json={
            "choices": [{"message": {
                "role": "assistant",
                "content": self._answer_for(payload)}}],
            "usage": {"prompt_tokens": 11, "completion_tokens": 5,
                      "total_tokens": 16},
        })

    def count(self, suffix: str) -> int:
        return sum(1 for request in self.requests
                   if request.url.path.endswith(suffix))


def make_settings(tmp_path, env: dict | None = None) -> Settings:
    base = {
        "APISCOPE_SQLITE_VEC_PATH": str(tmp_path / "store.db"),
        "APISCOPE_LLM_PROVIDER": "ollama",
    }
    base.update(env or {})
    return Settings.from_env(base)


@pytest.fixture
def fake() -> FakeProvider:
    return FakeProvider()


@pytest.fixture
def make_client(tmp_path, fake):
    clients = []

    def factory(env: dict | None = None, settings: Settings | None = None):
        app = create_app(settings or make_settings(tmp_path, env),
                         transport=fake.transport)
        client = TestClient(app)
        client.__enter__()
        clients.append(client)
        return client

    yield factory
    for client in clients:
        client.__exit__(None, None, None)


def wait_for_state(client: TestClient, state: str,
                   headers: dict | None = None,
                   timeout: float = 5.0) -> dict:
    deadline = time.time() + timeout
    last = {}
    while time.time() < deadline:
        last = client.get("/internal/v1/index",
                          headers=headers or {}).json()
        if last["state"] == state:
            return last
        time.sleep(0.02)
    raise AssertionError(f"index never reached {state}: {last}")


def make_document(doc_id: str = "doc-1", method: str = "POST",
                  path: str = "/api/payments",
                  controller: str = "PaymentController",
                  summary: str = "Create a payment",
                  service: str = "local",
                  path_params: str = "none",
                  required_params: str = "none",
                  optional_params: str = "none",
                  body_type: str = "PaymentRequest",
                  body_fields: str = "amount (long, required), "
                                     "currency (String, required)"
                  ) -> dict:
    text = f"""Endpoint         : [{method}] {path}
Service          : {service}
Controller       : {controller}
Method           : handle
Path Params      : {path_params}
Required Params  : {required_params}
Optional Params  : {optional_params}
Header Params    : none
Cookie Params    : none
Request Body     : {body_type}
Request Body Fields : {body_fields}
Response Type    : PaymentResponse
Response Fields  : none
Consumes         : application/json
Produces         : application/json
Deprecated       : no
Auth Required    : no
Summary          : {summary}
"""
    return {
        "id": doc_id,
        "text": text,
        "metadata": {
            "path": path,
            "httpMethod": method,
            "controller": controller,
            "package": "com.example.payments",
            "method": "handle",
            "serviceName": service,
        },
    }


def sync_documents(client: TestClient, documents: list,
                   headers: dict | None = None) -> dict:
    response = client.post("/internal/v1/documents/sync",
                           json={"documents": documents,
                                 "fingerprint": None},
                           headers=headers or {})
    assert response.status_code == 202, response.text
    return response.json()
