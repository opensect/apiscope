package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.model.ChatStreamEvent;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.testing.MockDataResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Thin HTTP client for the separate Python APIScope AI service
 * ({@code {apiscope.ai-service.base-url}/internal/v1}). Every AI feature
 * — chat, streaming chat, endpoint indexing, mock-data generation, model
 * listing, provider settings and usage — is a call to this service;
 * Java contains no AI implementation, provider client or API key.
 *
 * <p>Provider API keys entered in the UI transit this client's memory
 * only: they are forwarded in the request body to the AI service and
 * are never stored, logged or echoed back. The optional
 * {@code apiscope.ai-service.token} is sent as
 * {@code X-APIScope-AI-Token} when configured.</p>
 *
 * <p>Failure contract: a service that is down, misconfigured or
 * disabled raises {@link AiServiceException} 503
 * {@code ai-service-unavailable}; a timeout raises 504
 * {@code ai-service-timeout}; an error answer from the service itself
 * ({@code {error, kind}}) is proxied with its own status and kind.
 * Nothing here blocks host startup.</p>
 */
@Component
public class AiServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AiServiceClient.class);

    /** Header carrying the optional shared token for the AI service. */
    public static final String TOKEN_HEADER = "X-APIScope-AI-Token";

    private final ApiScopeProperties.AiService settings;
    private final ObjectMapper mapper;
    private final AiServiceTransport transport;
    /** Null when {@code base-url} is not a usable http(s) URL. */
    private final URI baseUri;

    // Briefly-cached index snapshot so status polling stays cheap (and
    // fast) while the AI service is down.
    private volatile IndexSnapshot cachedIndex;
    private volatile Instant cachedIndexAt = Instant.EPOCH;

    @Autowired
    public AiServiceClient(ApiScopeProperties properties) {
        this(properties.aiService(), defaultMapper());
    }

    AiServiceClient(ApiScopeProperties.AiService settings, ObjectMapper mapper) {
        this(settings, mapper, new JdkAiServiceTransport(
                Duration.ofSeconds(settings.connectTimeoutSeconds())));
    }

    AiServiceClient(ApiScopeProperties.AiService settings, ObjectMapper mapper,
                    AiServiceTransport transport) {
        this.settings = settings;
        this.mapper = mapper;
        this.transport = transport;
        this.baseUri = parseBaseUri(settings.baseUrl());
        if (settings.enabled() && baseUri == null) {
            log.warn("[APIScope] apiscope.ai-service.base-url is not a valid "
                    + "http(s) URL — AI features are unavailable until it is "
                    + "fixed. The rest of APIScope works normally.");
        }
    }

    private static ObjectMapper defaultMapper() {
        return new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    private static URI parseBaseUri(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            String scheme = uri.getScheme();
            if (uri.getHost() == null
                    || !("http".equals(scheme) || "https".equals(scheme))) {
                return null;
            }
            return uri;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public boolean enabled() {
        return settings.enabled();
    }

    /** Streaming read timeout, for the SSE emitter lifetime. */
    public int streamTimeoutSeconds() {
        return settings.streamTimeoutSeconds();
    }

    /** One proxied answer: HTTP status plus the JSON body (never null). */
    public record Result(int status, JsonNode body) {}

    /**
     * Index/health snapshot for the status endpoint. {@code index} is the
     * service's {@code GET /internal/v1/index} body when reachable, else
     * null and {@code error} explains why in plain English.
     */
    public record IndexSnapshot(boolean enabled, boolean reachable,
                                JsonNode index, String error) {}

    // ------------------------------------------------------------------
    // Index status (cached briefly, short timeout)
    // ------------------------------------------------------------------

    public IndexSnapshot indexSnapshot() {
        if (!settings.enabled()) {
            return new IndexSnapshot(false, false, null,
                    AiServiceException.DISABLED_MESSAGE);
        }
        Instant now = Instant.now();
        IndexSnapshot cached = cachedIndex;
        if (cached != null && settings.statusCacheSeconds() > 0
                && cachedIndexAt.plusSeconds(settings.statusCacheSeconds())
                        .isAfter(now)) {
            return cached;
        }
        IndexSnapshot fresh;
        try {
            Result result = request("GET", "/index", null,
                    settings.statusTimeoutSeconds());
            if (result.status() >= 200 && result.status() < 300) {
                fresh = new IndexSnapshot(true, true, result.body(), null);
            } else {
                fresh = new IndexSnapshot(true, false, null,
                        errorMessage(result, "The AI service reported an "
                                + "index problem."));
            }
        } catch (AiServiceException ex) {
            fresh = new IndexSnapshot(true, false, null, ex.getMessage());
        }
        cachedIndex = fresh;
        cachedIndexAt = now;
        return fresh;
    }

    /** Drops the cached index snapshot (after reindex/config changes). */
    public void invalidateIndexCache() {
        cachedIndex = null;
        cachedIndexAt = Instant.EPOCH;
    }

    // ------------------------------------------------------------------
    // Documents / reindex
    // ------------------------------------------------------------------

    /**
     * Pushes the full endpoint document set to the AI service
     * ({@code POST /documents/sync}, answers 202). Throws
     * {@link AiServiceException} when the service cannot take it; the
     * document-sync service owns retry/backoff.
     */
    public void syncDocuments(List<EndpointDocuments.Document> documents,
                              String fingerprint) {
        syncDocuments(documents, fingerprint, false);
    }

    /**
     * As above; {@code force} re-embeds every document in the same
     * single indexing job (manual reindex), so documents are never
     * embedded twice by a sync followed by a separate reindex call.
     */
    public void syncDocuments(List<EndpointDocuments.Document> documents,
                              String fingerprint, boolean force) {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode docs = body.putArray("documents");
        for (EndpointDocuments.Document document : documents) {
            ObjectNode node = docs.addObject();
            node.put("id", document.id());
            node.put("text", document.text());
            node.set("metadata", mapper.valueToTree(document.metadata()));
        }
        body.put("fingerprint", fingerprint);
        body.put("force", force);
        requestOk("POST", "/documents/sync", body, settings.readTimeoutSeconds());
        invalidateIndexCache();
    }

    /** Asks the AI service to re-index what it already has (202). */
    public void reindex() {
        requestOk("POST", "/index/reindex", mapper.createObjectNode(),
                settings.readTimeoutSeconds());
        invalidateIndexCache();
    }

    // ------------------------------------------------------------------
    // Chat
    // ------------------------------------------------------------------

    public ChatResponse chat(ChatRequest request) {
        JsonNode body = requestOk("POST", "/chat", chatBody(request),
                settings.readTimeoutSeconds());
        String answer = textOrNull(body.get("answer"));
        if (answer == null) {
            throw new AiServiceException(502, "ai-service-error",
                    "The AI service returned an answer APIScope could not "
                            + "read. Please try again.");
        }
        List<ChatResponse.Source> sources = new ArrayList<>();
        JsonNode rawSources = body.get("sources");
        if (rawSources != null && rawSources.isArray()) {
            for (JsonNode source : rawSources) {
                String method = textOrNull(source.get("method"));
                String path = textOrNull(source.get("path"));
                if (method != null && path != null) {
                    sources.add(new ChatResponse.Source(method, path,
                            textOrNull(source.get("serviceName"))));
                }
            }
        }
        return new ChatResponse(answer, sources);
    }

    /** Callbacks for {@link #chatStream}; invoked on the HTTP thread. */
    public interface StreamListener {
        void onEvent(ChatStreamEvent event);
        void onError(AiServiceException error);
        void onComplete();
    }

    /**
     * Streaming chat: SSE events from the AI service
     * ({@code sources} / {@code token} / {@code error}) are passed
     * through unchanged; the service's {@code done} event (or the
     * stream closing) completes normally. A service that cannot be
     * reached reports {@link AiServiceException} via
     * {@link StreamListener#onError} before any event. Returns a
     * cancel handle for client disconnects.
     */
    public Runnable chatStream(ChatRequest request, StreamListener listener) {
        AiServiceTransport.Request httpRequest;
        try {
            httpRequest = newRequest("/chat/stream", chatBody(request),
                    settings.streamTimeoutSeconds());
        } catch (AiServiceException ex) {
            listener.onError(ex);
            return () -> {};
        }
        CompletableFuture<AiServiceTransport.StreamResponse> future =
                transport.sendStream(httpRequest);
        future.whenComplete((response, failure) -> {
            if (failure != null) {
                if (!future.isCancelled()) {
                    listener.onError(mapFailure(unwrap(failure)));
                }
                return;
            }
            try (Stream<String> lines = response.lines()) {
                if (response.status() < 200 || response.status() >= 300) {
                    String raw = String.join("\n", lines.toList());
                    listener.onError(errorFrom(response.status(), raw,
                            "The AI service could not answer right now."));
                    return;
                }
                SseParser parser = new SseParser(listener);
                lines.forEach(parser::accept);
                parser.finish();
            } catch (RuntimeException ex) {
                if (!future.isCancelled()) {
                    listener.onError(mapFailure(ex));
                }
            }
        });
        return () -> future.cancel(true);
    }

    /** Incremental SSE parser: event/data lines, blank line dispatches. */
    private static final class SseParser {
        private final StreamListener listener;
        private String eventName = "message";
        private final StringBuilder data = new StringBuilder();
        private boolean sawData;
        private boolean terminated;

        SseParser(StreamListener listener) {
            this.listener = listener;
        }

        void accept(String line) {
            if (terminated) return;
            if (line.isEmpty()) {
                dispatch();
            } else if (line.startsWith("event:")) {
                eventName = line.substring(6).trim();
            } else if (line.startsWith("data:")) {
                // SSE: one optional leading space is framing; the rest
                // (including token-leading spaces) is data.
                String value = line.substring(5);
                if (value.startsWith(" ")) value = value.substring(1);
                if (sawData) data.append('\n');
                data.append(value);
                sawData = true;
            }
            // Comments (":...") and other fields are ignored.
        }

        void finish() {
            if (terminated) return;
            dispatch();
            if (!terminated) {
                terminated = true;
                listener.onComplete();
            }
        }

        private void dispatch() {
            if (!sawData) {
                eventName = "message";
                return;
            }
            String type = eventName;
            String payload = data.toString();
            eventName = "message";
            data.setLength(0);
            sawData = false;
            if ("done".equals(type)) {
                terminated = true;
                listener.onComplete();
            } else if ("sources".equals(type) || "token".equals(type)
                    || "error".equals(type)) {
                listener.onEvent(new ChatStreamEvent(type, payload));
                if ("error".equals(type)) {
                    terminated = true;
                    listener.onComplete();
                }
            }
            // Unknown event types are dropped, never forwarded blindly.
        }
    }

    private ObjectNode chatBody(ChatRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("question", request.question());
        ArrayNode history = body.putArray("history");
        for (ChatRequest.HistoryMessage turn : request.history()) {
            ObjectNode node = history.addObject();
            node.put("role", turn.role());
            node.put("content", turn.content());
        }
        return body;
    }

    // ------------------------------------------------------------------
    // Mock data
    // ------------------------------------------------------------------

    /**
     * Mock inputs for one endpoint: the full endpoint metadata JSON is
     * resolved Java-side (the browser only names method + path) and sent
     * to the AI service, which is the only generator — failures are
     * errors, never invented fallback values.
     */
    public MockDataResponse mockData(ApiEndpointMetadata endpoint) {
        ObjectNode body = mapper.createObjectNode();
        body.set("endpoint", mapper.valueToTree(endpoint));
        JsonNode result = requestOk("POST", "/mock-data", body,
                settings.readTimeoutSeconds());
        try {
            MockDataResponse response =
                    mapper.treeToValue(result, MockDataResponse.class);
            if (response == null || response.values() == null) {
                throw new AiServiceException(502, "ai-service-error",
                        "The AI service returned mock data APIScope could "
                                + "not read. Please try again.");
            }
            return response;
        } catch (JsonProcessingException ex) {
            throw new AiServiceException(502, "ai-service-error",
                    "The AI service returned mock data APIScope could not "
                            + "read. Please try again.", ex);
        }
    }

    // ------------------------------------------------------------------
    // Models / config / usage (shape-preserving proxies)
    // ------------------------------------------------------------------

    public Result models(String provider) {
        String path = provider == null || provider.isBlank()
                ? "/models"
                : "/models?provider=" + URLEncoder.encode(
                        provider.trim(), StandardCharsets.UTF_8);
        return request("GET", path, null, settings.readTimeoutSeconds());
    }

    /** Model listing with a key entered in the UI; forwarded, never stored. */
    public Result models(String provider, String apiKey) {
        ObjectNode body = mapper.createObjectNode();
        if (provider != null) body.put("provider", provider);
        if (apiKey != null) body.put("apiKey", apiKey);
        return request("POST", "/models", body, settings.readTimeoutSeconds());
    }

    public Result config() {
        return request("GET", "/config", null, settings.readTimeoutSeconds());
    }

    /** Applies one side ({@code chat}|{@code embedding}); key forwarded only. */
    public Result applyConfig(String side, String provider, String model,
                              String apiKey) {
        ObjectNode body = mapper.createObjectNode();
        if (provider != null) body.put("provider", provider);
        if (model != null) body.put("model", model);
        if (apiKey != null) body.put("apiKey", apiKey);
        Result result = request("POST", "/config/" + side, body,
                settings.readTimeoutSeconds());
        invalidateIndexCache();
        return result;
    }

    public Result clearConfig(String side) {
        Result result = request("POST", "/config/" + side + "/clear",
                mapper.createObjectNode(), settings.readTimeoutSeconds());
        invalidateIndexCache();
        return result;
    }

    public Result usage() {
        return request("GET", "/usage", null, settings.readTimeoutSeconds());
    }

    public Result resetUsage() {
        return request("POST", "/usage/reset", mapper.createObjectNode(),
                settings.readTimeoutSeconds());
    }

    // ------------------------------------------------------------------
    // Transport
    // ------------------------------------------------------------------

    /** Like {@link #request} but a non-2xx answer becomes an exception. */
    JsonNode requestOk(String method, String path, JsonNode body,
                       int timeoutSeconds) {
        Result result = request(method, path, body, timeoutSeconds);
        if (result.status() >= 200 && result.status() < 300) {
            return result.body();
        }
        throw new AiServiceException(result.status(),
                kindOf(result.body()),
                errorMessage(result, "The AI service could not complete "
                        + "that request. Please try again."));
    }

    /**
     * One JSON call. Only unreachable/disabled/timeout raise
     * {@link AiServiceException}; any HTTP answer (including the
     * service's own {@code {error, kind}}) is returned for proxying.
     */
    Result request(String method, String path, JsonNode body,
                   int timeoutSeconds) {
        AiServiceTransport.Request httpRequest =
                newRequest(method, path, body, timeoutSeconds);
        try {
            AiServiceTransport.Response response =
                    transport.send(httpRequest);
            return new Result(response.status(), parseBody(response.body()));
        } catch (IOException ex) {
            throw mapFailure(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw AiServiceException.unavailable(ex);
        }
    }

    private AiServiceTransport.Request newRequest(String path, JsonNode body,
                                                  int timeoutSeconds) {
        return newRequest("POST", path, body, timeoutSeconds);
    }

    private AiServiceTransport.Request newRequest(String method, String path,
                                                  JsonNode body,
                                                  int timeoutSeconds) {
        if (!settings.enabled()) throw AiServiceException.disabled();
        if (baseUri == null) throw AiServiceException.unavailable(null);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (settings.token() != null) {
            headers.put(TOKEN_HEADER, settings.token());
        }
        String json = null;
        if (!"GET".equals(method)) {
            try {
                json = mapper.writeValueAsString(
                        body == null ? mapper.createObjectNode() : body);
            } catch (JsonProcessingException ex) {
                throw new AiServiceException(500, "ai-service-error",
                        "APIScope could not prepare that AI request.", ex);
            }
            headers.put("Content-Type", "application/json");
        }
        return new AiServiceTransport.Request(method,
                URI.create(settings.baseUrl() + "/internal/v1" + path),
                Map.copyOf(headers), json,
                Duration.ofSeconds(timeoutSeconds));
    }

    private JsonNode parseBody(String raw) {
        if (raw == null || raw.isBlank()) return mapper.createObjectNode();
        try {
            JsonNode node = mapper.readTree(raw);
            return node == null ? mapper.createObjectNode() : node;
        } catch (JsonProcessingException ex) {
            // A non-JSON answer is not the contract; surface it as a
            // plain error body instead of leaking the raw payload.
            ObjectNode node = mapper.createObjectNode();
            node.put("error", "The AI service returned an answer APIScope "
                    + "could not read. Please try again.");
            node.put("kind", "ai-service-error");
            return node;
        }
    }

    private AiServiceException errorFrom(int status, String raw,
                                         String fallbackMessage) {
        JsonNode body = parseBody(raw);
        String message = textOrNull(body.get("error"));
        return new AiServiceException(status, kindOf(body),
                message == null ? fallbackMessage : message);
    }

    private static String kindOf(JsonNode body) {
        String kind = body == null ? null : textOrNull(body.get("kind"));
        return kind == null ? "ai-service-error" : kind;
    }

    private static String errorMessage(Result result, String fallback) {
        String message = textOrNull(result.body().get("error"));
        return message == null ? fallback : message;
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank()
                ? node.asText() : null;
    }

    private AiServiceException mapFailure(Throwable failure) {
        if (failure instanceof AiServiceException ai) return ai;
        if (failure instanceof HttpTimeoutException) {
            return new AiServiceException(504, "ai-service-timeout",
                    "The APIScope AI service took too long to answer. "
                            + "Please try again.", failure);
        }
        log.debug("[APIScope] AI service call failed ({})",
                failure == null ? "unknown"
                        : failure.getClass().getSimpleName());
        return AiServiceException.unavailable(failure);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        return current == null ? failure : current;
    }

    /** Settings view for tests/diagnostics; token is never exposed. */
    Map<String, Object> describe() {
        return Map.of("enabled", settings.enabled(),
                "baseUrlConfigured", baseUri != null,
                "tokenConfigured", settings.token() != null);
    }
}
