package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * In-memory stub of the Python AI service behind the client's
 * transport seam: records every request (method, full internal path,
 * headers, body) and answers through a swappable handler. No socket
 * and no real Python process are involved; {@link #down()} simulates
 * an unreachable service.
 */
final class StubAiService implements AiServiceTransport {

    record Request(String method, String path, Map<String, String> headers,
                   String body) {
        String header(String name) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return null;
        }
    }

    record Response(int status, String body) {
        static Response json(int status, String body) {
            return new Response(status, body);
        }

        static Response sse(String body) {
            return new Response(200, body);
        }
    }

    interface Handler {
        Response handle(Request request);
    }

    final List<Request> requests = new CopyOnWriteArrayList<>();
    volatile Handler handler = request ->
            Response.json(404, "{\"error\":\"not stubbed\",\"kind\":\"stub\"}");
    private volatile boolean down;

    /** Stub that refuses every connection (service-down tests). */
    static StubAiService down() {
        StubAiService stub = new StubAiService();
        stub.down = true;
        return stub;
    }

    String baseUrl() {
        return "http://127.0.0.1:8765";
    }

    /** Properties pointing at this stub, with fast retries for tests. */
    ApiScopeProperties properties() {
        return properties(true, null);
    }

    ApiScopeProperties properties(boolean enabled, String token) {
        var resilience = new ApiScopeProperties.AiService.Resilience(
                true, 5, 30, 0, 0, 0, 32, 5);
        var ai = new ApiScopeProperties.AiService(enabled,
                ApiScopeProperties.AiService.Mode.EXTERNAL, baseUrl(), token,
                ApiScopeProperties.AiService.Embedded.defaults(), resilience,
                2, 10, 10, 2, 5, 1, 2, 0);
        return new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null, ai);
    }

    AiServiceClient client() {
        return client(properties());
    }

    AiServiceClient client(ApiScopeProperties properties) {
        return new AiServiceClient(properties.aiService(),
                new ObjectMapper(), this);
    }

    List<Request> requestsTo(String pathSuffix) {
        return requests.stream()
                .filter(request -> request.path().endsWith(pathSuffix))
                .toList();
    }

    @Override
    public AiServiceTransport.Response send(AiServiceTransport.Request request)
            throws IOException {
        Request recorded = record(request);
        if (down) throw new ConnectException("Connection refused");
        Response response = handler.handle(recorded);
        return new AiServiceTransport.Response(response.status(),
                response.body());
    }

    @Override
    public CompletableFuture<StreamResponse> sendStream(
            AiServiceTransport.Request request) {
        Request recorded = record(request);
        if (down) {
            return CompletableFuture.failedFuture(
                    new ConnectException("Connection refused"));
        }
        Response response = handler.handle(recorded);
        return CompletableFuture.completedFuture(new StreamResponse(
                response.status(),
                response.body().lines()));
    }

    private Request record(AiServiceTransport.Request request) {
        String path = request.uri().getPath()
                + (request.uri().getQuery() == null
                        ? "" : "?" + request.uri().getQuery());
        Request recorded = new Request(request.method(), path,
                request.headers(), request.body());
        requests.add(recorded);
        return recorded;
    }

    void close() {
        // In-memory only; nothing to stop.
    }

    static Stream<String> lines(String body) {
        return body.lines();
    }
}
