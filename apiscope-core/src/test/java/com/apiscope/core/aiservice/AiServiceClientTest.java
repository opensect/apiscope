package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatStreamEvent;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Thin-client contract tests against a stub AI service: exact internal
 * paths/bodies, token header, error proxying, degradation, streaming
 * passthrough, and key forwarding without storage/echo.
 */
class AiServiceClientTest {

    private StubAiService stub;

    @BeforeEach
    void startStub() throws Exception {
        stub = new StubAiService();
    }

    @AfterEach
    void stopStub() {
        stub.close();
    }

    private static ApiEndpointMetadata endpoint() {
        return new ApiEndpointMetadata("/api/users/{id}", "GET",
                "UserController", "com.example", "getUser", "Get a user",
                List.of("id"), List.of(), List.of("verbose"), null,
                List.of(), "UserResponse", false, false, "payments",
                List.of(), List.of("application/json"), List.of(), List.of(),
                List.of());
    }

    @Test
    @DisplayName("chat posts question+history and parses answer+sources")
    void chat_success() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200, """
                {"answer":"Use GET /api/users/{id}",
                 "sources":[{"method":"GET","path":"/api/users/{id}",
                              "serviceName":"payments"}]}""");
        var client = stub.client(stub.properties(true, "shared-token"));

        var response = client.chat(new ChatRequest("How do I get a user?",
                List.of(new ChatRequest.HistoryMessage("user", "users?"))));

        assertThat(response.answer()).isEqualTo("Use GET /api/users/{id}");
        assertThat(response.sources()).hasSize(1);
        assertThat(response.sources().get(0).serviceName())
                .isEqualTo("payments");
        var sent = stub.requests.get(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.path()).isEqualTo("/internal/v1/chat");
        assertThat(sent.header(AiServiceClient.TOKEN_HEADER))
                .isEqualTo("shared-token");
        var body = new ObjectMapper().readTree(sent.body());
        assertThat(body.get("question").asText())
                .isEqualTo("How do I get a user?");
        assertThat(body.get("history").get(0).get("role").asText())
                .isEqualTo("user");
        assertThat(body.get("history").get(0).get("content").asText())
                .isEqualTo("users?");
    }

    @Test
    @DisplayName("no token header is sent when no token is configured")
    void chat_noTokenHeaderWhenUnset() {
        stub.handler = request -> StubAiService.Response.json(200,
                "{\"answer\":\"ok\",\"sources\":[]}");
        stub.client().chat(new ChatRequest("hi"));
        assertThat(stub.requests.get(0)
                .header(AiServiceClient.TOKEN_HEADER)).isNull();
    }

    @Test
    @DisplayName("the service's own {error, kind} is proxied with its status")
    void chat_errorProxied() {
        stub.handler = request -> StubAiService.Response.json(502,
                "{\"error\":\"model down\",\"kind\":\"llm-error\"}");
        assertThatThrownBy(() -> stub.client().chat(new ChatRequest("hi")))
                .isInstanceOf(AiServiceException.class)
                .satisfies(ex -> {
                    var ai = (AiServiceException) ex;
                    assertThat(ai.status()).isEqualTo(502);
                    assertThat(ai.kind()).isEqualTo("llm-error");
                    assertThat(ai.getMessage()).isEqualTo("model down");
                });
    }

    @Test
    @DisplayName("service down -> 503 ai-service-unavailable, plain English")
    void chat_serviceDown() {
        var client = StubAiService.down().client();

        assertThatThrownBy(() -> client.chat(new ChatRequest("hi")))
                .isInstanceOf(AiServiceException.class)
                .satisfies(ex -> {
                    var error = (AiServiceException) ex;
                    assertThat(error.status()).isEqualTo(503);
                    assertThat(error.kind())
                            .isEqualTo("ai-service-unavailable");
                    assertThat(error.getMessage())
                            .contains("AI service is not reachable");
                });
        var snapshot = client.indexSnapshot();
        assertThat(snapshot.enabled()).isTrue();
        assertThat(snapshot.reachable()).isFalse();
        assertThat(snapshot.error()).contains("not reachable");
    }

    @Test
    @DisplayName("disabled -> 503 without any HTTP call")
    void chat_disabled() {
        var client = stub.client(stub.properties(false, null));
        assertThatThrownBy(() -> client.chat(new ChatRequest("hi")))
                .isInstanceOf(AiServiceException.class)
                .satisfies(ex -> {
                    var error = (AiServiceException) ex;
                    assertThat(error.status()).isEqualTo(503);
                    assertThat(error.kind())
                            .isEqualTo("ai-service-unavailable");
                    assertThat(error.getMessage()).contains("turned off");
                });
        assertThat(stub.requests).isEmpty();
        var snapshot = client.indexSnapshot();
        assertThat(snapshot.enabled()).isFalse();
        assertThat(snapshot.reachable()).isFalse();
    }

    @Test
    @DisplayName("misconfigured base URL degrades instead of failing startup")
    void misconfiguredBaseUrl() {
        var ai = ApiScopeProperties.AiService.defaults()
                .withBaseUrl("not a url");
        var properties = new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null, ai);
        var client = new AiServiceClient(properties);
        assertThatThrownBy(() -> client.chat(new ChatRequest("hi")))
                .isInstanceOf(AiServiceException.class)
                .extracting(ex -> ((AiServiceException) ex).status())
                .isEqualTo(503);
    }

    @Test
    @DisplayName("mock-data sends the full endpoint JSON and parses values")
    void mockData_success() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200, """
                {"source":"llm","provider":"groq","message":"Generated",
                 "values":{"pathParams":{"id":"42"},"queryParams":{},
                           "headers":{},"body":null}}""");

        var response = stub.client().mockData(endpoint());

        assertThat(response.source()).isEqualTo("llm");
        assertThat(response.provider()).isEqualTo("groq");
        assertThat(response.values().pathParams()).containsEntry("id", "42");
        var sent = stub.requests.get(0);
        assertThat(sent.path()).isEqualTo("/internal/v1/mock-data");
        var endpointJson = new ObjectMapper().readTree(sent.body())
                .get("endpoint");
        assertThat(endpointJson.get("path").asText())
                .isEqualTo("/api/users/{id}");
        assertThat(endpointJson.get("httpMethod").asText()).isEqualTo("GET");
        assertThat(endpointJson.get("serviceName").asText())
                .isEqualTo("payments");
        assertThat(endpointJson.get("pathParams").get(0).asText())
                .isEqualTo("id");
    }

    @Test
    @DisplayName("models/config/usage proxy paths; entered key forwarded, never echoed")
    void settingsProxy_keyForwarding() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200,
                "{\"ok\":true}");
        var client = stub.client();

        client.models("gemini");
        client.models("gemini", "entered-secret-key");
        client.config();
        client.applyConfig("chat", "groq", "llama-3.3-70b-versatile",
                "entered-secret-key");
        client.clearConfig("embedding");
        client.usage();
        client.resetUsage();

        assertThat(stub.requests).extracting(StubAiService.Request::path)
                .containsExactly(
                        "/internal/v1/models?provider=gemini",
                        "/internal/v1/models",
                        "/internal/v1/config",
                        "/internal/v1/config/chat",
                        "/internal/v1/config/embedding/clear",
                        "/internal/v1/usage",
                        "/internal/v1/usage/reset");
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(stub.requests.get(1).body())
                .get("apiKey").asText()).isEqualTo("entered-secret-key");
        var applyBody = mapper.readTree(stub.requests.get(3).body());
        assertThat(applyBody.get("provider").asText()).isEqualTo("groq");
        assertThat(applyBody.get("apiKey").asText())
                .isEqualTo("entered-secret-key");
        // The key exists only in the forwarded bodies: client state and
        // its description never carry it.
        assertThat(client.describe().toString())
                .doesNotContain("entered-secret-key");
    }

    @Test
    @DisplayName("document sync posts documents+fingerprint; reindex posts 202 call")
    void syncAndReindex() throws Exception {
        stub.handler = request -> StubAiService.Response.json(202, "{}");
        var client = stub.client();
        var documents = EndpointDocuments.toDocuments(List.of(endpoint()));
        String fingerprint = EndpointDocuments.fingerprint(documents);

        client.syncDocuments(documents, fingerprint);
        client.reindex();

        var sync = stub.requests.get(0);
        assertThat(sync.path()).isEqualTo("/internal/v1/documents/sync");
        var body = new ObjectMapper().readTree(sync.body());
        assertThat(body.get("fingerprint").asText()).isEqualTo(fingerprint);
        var document = body.get("documents").get(0);
        assertThat(document.get("id").asText())
                .isEqualTo(documents.get(0).id());
        assertThat(document.get("text").asText())
                .contains("[GET] /api/users/{id}");
        assertThat(document.get("metadata").get("serviceName").asText())
                .isEqualTo("payments");
        assertThat(stub.requests.get(1).path())
                .isEqualTo("/internal/v1/index/reindex");
    }

    @Test
    @DisplayName("index snapshot is cached briefly")
    void indexSnapshot_cached() {
        stub.handler = request -> StubAiService.Response.json(200,
                "{\"state\":\"ready\",\"documentCount\":1}");
        var client = stub.client();

        assertThat(client.indexSnapshot().reachable()).isTrue();
        assertThat(client.indexSnapshot().index()
                .path("state").asText()).isEqualTo("ready");
        assertThat(stub.requestsTo("/index")).hasSize(1);

        client.invalidateIndexCache();
        client.indexSnapshot();
        assertThat(stub.requestsTo("/index")).hasSize(2);
    }

    @Test
    @DisplayName("streaming passes sources/token/error events through verbatim")
    void chatStream_passthrough() throws Exception {
        stub.handler = request -> StubAiService.Response.sse(
                "event: sources\n"
                        + "data: [{\"method\":\"GET\",\"path\":\"/api/users\"}]\n\n"
                        + "event: token\n"
                        + "data: Use\n\n"
                        + "event: token\n"
                        + "data:  GET /api/users\n\n"
                        + "event: done\n"
                        + "data: [DONE]\n\n");
        var events = new CopyOnWriteArrayList<ChatStreamEvent>();
        var done = new CountDownLatch(1);
        var failure = new AtomicReference<AiServiceException>();

        stub.client().chatStream(new ChatRequest("hi"),
                new AiServiceClient.StreamListener() {
                    @Override
                    public void onEvent(ChatStreamEvent event) {
                        events.add(event);
                    }

                    @Override
                    public void onError(AiServiceException error) {
                        failure.set(error);
                        done.countDown();
                    }

                    @Override
                    public void onComplete() {
                        done.countDown();
                    }
                });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNull();
        assertThat(events).extracting(ChatStreamEvent::type)
                .containsExactly("sources", "token", "token");
        // Token-leading space is data, not SSE framing.
        assertThat(events.get(2).data()).isEqualTo(" GET /api/users");
        assertThat(stub.requests.get(0).path())
                .isEqualTo("/internal/v1/chat/stream");
    }

    @Test
    @DisplayName("streaming error event and non-200 answer surface as errors")
    void chatStream_errors() throws Exception {
        stub.handler = request -> StubAiService.Response.sse(
                "event: error\n"
                        + "data: {\"error\":\"model down\",\"kind\":\"llm-error\"}\n\n");
        var events = new CopyOnWriteArrayList<ChatStreamEvent>();
        var done = new CountDownLatch(1);
        stub.client().chatStream(new ChatRequest("hi"), listener(events, done));
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("error");
        assertThat(events.get(0).data()).contains("llm-error");

        stub.handler = request -> StubAiService.Response.json(503,
                "{\"error\":\"index empty\",\"kind\":\"index-empty\"}");
        var failure = new AtomicReference<AiServiceException>();
        var done2 = new CountDownLatch(1);
        stub.client().chatStream(new ChatRequest("hi"),
                new AiServiceClient.StreamListener() {
                    @Override
                    public void onEvent(ChatStreamEvent event) {
                    }

                    @Override
                    public void onError(AiServiceException error) {
                        failure.set(error);
                        done2.countDown();
                    }

                    @Override
                    public void onComplete() {
                        done2.countDown();
                    }
                });
        assertThat(done2.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNotNull();
        assertThat(failure.get().status()).isEqualTo(503);
        assertThat(failure.get().kind()).isEqualTo("index-empty");
    }

    private AiServiceClient.StreamListener listener(
            List<ChatStreamEvent> events, CountDownLatch done) {
        return new AiServiceClient.StreamListener() {
            @Override
            public void onEvent(ChatStreamEvent event) {
                events.add(event);
            }

            @Override
            public void onError(AiServiceException error) {
                done.countDown();
            }

            @Override
            public void onComplete() {
                done.countDown();
            }
        };
    }
}
