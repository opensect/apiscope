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

import com.apiscope.core.aiservice.embedded.EmbeddedAiServiceManager;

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
 * <p>Failure contract: a service that is down, starting, misconfigured
 * or disabled raises {@link AiServiceException} 503
 * {@code ai-service-unavailable}; a timeout raises 504
 * {@code ai-service-timeout}; an error answer from the service itself
 * ({@code {error, kind}}) is proxied with its own status and kind.
 * Nothing here blocks host startup. Calls are bulkhead-limited,
 * circuit-broken after consecutive transport failures, retried only
 * for idempotent operations, and carry a correlation ID.</p>
 */
@Component
public class AiServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AiServiceClient.class);

    /** Header carrying the optional shared token for the AI service. */
    public static final String TOKEN_HEADER = "X-APIScope-AI-Token";

    private final ApiScopeProperties.AiService settings;
    private final ObjectMapper mapper;
    private final AiServiceTransport transport;
    private final AiServiceEndpointProvider endpointProvider;
    private final AiCircuitBreaker circuitBreaker;
    private final AiServiceMetrics metrics = new AiServiceMetrics();
    private final java.util.concurrent.Semaphore bulkhead;

    // Briefly-cached index snapshot so status polling stays cheap (and
    // fast) while the AI service is down.
    private volatile IndexSnapshot cachedIndex;
    private volatile Instant cachedIndexAt = Instant.EPOCH;
    private volatile String cachedIndexFor;
    private volatile long cachedIndexTtlSeconds;
    /** Single-flight: one status fetch at a time, no thundering herd. */
    private final Object indexCacheLock = new Object();

    @Autowired
    public AiServiceClient(ApiScopeProperties properties,
                           EmbeddedAiServiceManager endpointProvider) {
        this(properties.aiService(), defaultMapper(),
                new JdkAiServiceTransport(Duration.ofSeconds(
                        properties.aiService().connectTimeoutSeconds()),
                        properties.aiService().maxResponseKb() * 1024,
                        properties.aiService().maxStreamResponseKb() * 1024),
                endpointProvider);
    }

    /** Manual wiring without the embedded manager (tests/tools). */
    public AiServiceClient(ApiScopeProperties properties) {
        this(properties.aiService(), defaultMapper());
    }

    AiServiceClient(ApiScopeProperties.AiService settings, ObjectMapper mapper) {
        this(settings, mapper, new JdkAiServiceTransport(
                Duration.ofSeconds(settings.connectTimeoutSeconds()),
                settings.maxResponseKb() * 1024,
                settings.maxStreamResponseKb() * 1024));
    }

    AiServiceClient(ApiScopeProperties.AiService settings, ObjectMapper mapper,
                    AiServiceTransport transport) {
        this(settings, mapper, transport,
                new ExternalAiServiceEndpointProvider(settings));
    }

    AiServiceClient(ApiScopeProperties.AiService settings, ObjectMapper mapper,
                    AiServiceTransport transport,
                    AiServiceEndpointProvider endpointProvider) {
        this.settings = settings;
        this.mapper = mapper;
        this.transport = transport;
        this.endpointProvider = endpointProvider;
        this.circuitBreaker = new AiCircuitBreaker(settings.resilience());
        this.bulkhead = new java.util.concurrent.Semaphore(
                settings.resilience().maxConcurrentCalls(), true);
        if (settings.effectiveMode()
                == ApiScopeProperties.AiService.Mode.EXTERNAL
                && endpointProvider.snapshot().baseUri() == null) {
            log.warn("[APIScope] apiscope.ai-service.base-url is not a valid "
                    + "http(s) URL — AI features are unavailable until it is "
                    + "fixed. The rest of APIScope works normally.");
        }
    }

    private static ObjectMapper defaultMapper() {
        return new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public boolean enabled() {
        return settings.aiEnabled();
    }

    /** Current endpoint snapshot (mode/state/message, no secrets). */
    public AiServiceEndpointProvider.Snapshot endpointSnapshot() {
        return endpointProvider.snapshot();
    }

    /** Call counters + breaker state for the status endpoint. */
    public java.util.Map<String, Object> metricsSnapshot() {
        return metrics.snapshot(circuitBreaker);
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
                                JsonNode index, String error,
                                String mode, String state, String message) {
        public IndexSnapshot(boolean enabled, boolean reachable, JsonNode index,
                      String error) {
            this(enabled, reachable, index, error, null, null, null);
        }
    }

    // ------------------------------------------------------------------
    // Index status (cached briefly, short timeout)
    // ------------------------------------------------------------------

    public IndexSnapshot indexSnapshot() {
        var endpoint = endpointProvider.snapshot();
        if (!endpoint.enabled()) {
            return new IndexSnapshot(false, false, null,
                    AiServiceException.DISABLED_MESSAGE,
                    endpoint.mode().wireName(),
                    endpoint.state().wireName(), endpoint.message());
        }
        if (!endpoint.hasEndpoint()) {
            return new IndexSnapshot(true, false, null,
                    endpoint.message() == null
                            ? AiServiceException.UNAVAILABLE_MESSAGE
                            : endpoint.message(),
                    endpoint.mode().wireName(),
                    endpoint.state().wireName(), endpoint.message());
        }
        // Cache is keyed to the endpoint identity: a restarted child
        // on a new port must never be served the old child's status.
        String cacheKey = endpoint.mode().wireName() + "|"
                + endpoint.baseUri();
        IndexSnapshot cached = freshCache(cacheKey);
        if (cached != null) return cached;
        synchronized (indexCacheLock) {
            cached = freshCache(cacheKey);
            if (cached != null) return cached;
            IndexSnapshot fresh;
            try {
                Result result = request("GET", "/index", null,
                        settings.statusTimeoutSeconds(), false);
                if (result.status() >= 200 && result.status() < 300) {
                    fresh = new IndexSnapshot(true, true, result.body(),
                            null, endpoint.mode().wireName(), "ready",
                            null);
                } else {
                    fresh = new IndexSnapshot(true, false, null,
                            errorMessage(result, "The AI service reported "
                                    + "an index problem."),
                            endpoint.mode().wireName(),
                            endpoint.state().wireName(),
                            endpoint.message());
                }
            } catch (AiServiceException ex) {
                fresh = new IndexSnapshot(true, false, null,
                        ex.getMessage(), endpoint.mode().wireName(),
                        endpoint.state().wireName(), endpoint.message());
            }
            cachedIndex = fresh;
            cachedIndexFor = cacheKey;
            cachedIndexAt = Instant.now();
            // Failures are cached only briefly so recovery shows up
            // promptly; successes use the full configured window.
            cachedIndexTtlSeconds = fresh.reachable()
                    ? settings.statusCacheSeconds()
                    : Math.min(settings.statusCacheSeconds(),
                            settings.statusTimeoutSeconds());
            return fresh;
        }
    }

    private IndexSnapshot freshCache(String cacheKey) {
        IndexSnapshot cached = cachedIndex;
        if (cached == null || !cacheKey.equals(cachedIndexFor)
                || cachedIndexTtlSeconds <= 0) {
            return null;
        }
        return cachedIndexAt.plusSeconds(cachedIndexTtlSeconds)
                .isAfter(Instant.now()) ? cached : null;
    }

    /** Drops the cached index snapshot (after reindex/config changes). */
    public void invalidateIndexCache() {
        cachedIndex = null;
        cachedIndexFor = null;
        cachedIndexAt = Instant.EPOCH;
        cachedIndexTtlSeconds = 0;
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
        syncDocuments(documents, fingerprint, force, true);
    }

    /** Background sync must not defeat embedded lazy start. */
    void syncDocuments(List<EndpointDocuments.Document> documents,
                       String fingerprint, boolean force,
                       boolean triggerEmbeddedStart) {
        // Pre-check the caps the service enforces, so an oversized
        // set fails here in plain English instead of retrying a
        // request the service will always reject.
        if (documents.size() > settings.syncMaxDocuments()) {
            throw new AiServiceException(400, "documents-too-large",
                    "There are " + documents.size() + " endpoint "
                            + "documents to index, more than the limit of "
                            + settings.syncMaxDocuments()
                            + " (apiscope.ai-service.sync-max-documents). "
                            + "The existing index was left as is.");
        }
        for (EndpointDocuments.Document document : documents) {
            if (document.text() != null && document.text().length()
                    > settings.syncMaxDocumentTextChars()) {
                throw new AiServiceException(400, "documents-too-large",
                        "One endpoint document is longer than the limit "
                                + "of "
                                + settings.syncMaxDocumentTextChars()
                                + " characters (apiscope.ai-service."
                                + "sync-max-document-text-chars). The "
                                + "existing index was left as is.");
            }
        }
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
        requestOk("POST", "/documents/sync", body,
                settings.readTimeoutSeconds(), triggerEmbeddedStart);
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
        AiCircuitBreaker.Permit permit = circuitBreaker.tryAcquirePermit();
        if (permit == null) {
            metrics.circuitBreakerRejected();
            listener.onError(AiServiceException.unavailable(null));
            return () -> {};
        }
        try {
            acquireBulkhead();
        } catch (AiServiceException ex) {
            // Bulkhead rejection must not leak the half-open probe.
            circuitBreaker.onAbandoned(permit);
            listener.onError(ex);
            return () -> {};
        }
        long started = System.nanoTime();
        // Cancellation state: cancelling closes the HTTP connection
        // via the transport's close action (stopping the service
        // generating), settles the bulkhead/breaker exactly once and
        // suppresses further listener callbacks. Cancelling only the
        // future would leave an already-streaming body running.
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var settled = new java.util.concurrent.atomic.AtomicBoolean();
        var activeResponse = new java.util.concurrent.atomic
                .AtomicReference<AiServiceTransport.StreamResponse>();
        Runnable settleCancelled = () -> {
            if (settled.compareAndSet(false, true)) {
                bulkhead.release();
                circuitBreaker.onAbandoned(permit);
                metrics.record(elapsedMillis(started), false);
            }
        };
        CompletableFuture<AiServiceTransport.StreamResponse> future;
        try {
            future = transport.sendStream(httpRequest);
        } catch (RuntimeException ex) {
            if (settled.compareAndSet(false, true)) {
                bulkhead.release();
                circuitBreaker.onTransportFailure();
                metrics.record(elapsedMillis(started), true);
            }
            listener.onError(mapFailure(ex));
            return () -> {};
        }
        // Consume on a virtual thread, never the caller's: if the
        // future is already complete, plain whenComplete would run
        // the whole stream inline on the request thread.
        future.whenCompleteAsync((response, failure) -> {
            if (cancelled.get()) {
                if (response != null) response.closeAction().run();
                settleCancelled.run();
                return;
            }
            try {
                if (failure != null) {
                    listener.onError(mapFailure(unwrap(failure)));
                    return;
                }
                activeResponse.set(response);
                if (cancelled.get()) {
                    response.closeAction().run();
                    return;
                }
                try (Stream<String> lines = response.lines()) {
                    if (response.status() < 200
                            || response.status() >= 300) {
                        listener.onError(errorFrom(response.status(),
                                readCapped(lines),
                                "The AI service could not answer "
                                        + "right now."));
                        return;
                    }
                    SseParser parser = new SseParser(listener);
                    long totalChars = 0;
                    long capChars = settings.maxStreamResponseKb()
                            * 1024L;
                    // Iterator loop, not forEach: cancellation closes
                    // the connection from another thread, which
                    // unblocks the pending read; closing the Stream
                    // itself mid-terminal-operation can deadlock.
                    var iterator = lines.iterator();
                    while (!cancelled.get() && iterator.hasNext()) {
                        String line = iterator.next();
                        totalChars += line.length() + 1L;
                        if (totalChars > capChars) {
                            throw new AiServiceException(502,
                                    "ai-service-error",
                                    "The AI service sent more streaming "
                                            + "data than APIScope accepts "
                                            + "(apiscope.ai-service."
                                            + "max-stream-response-kb). "
                                            + "Please try again.");
                        }
                        if (!cancelled.get()) parser.accept(line);
                    }
                    if (!cancelled.get()) parser.finish();
                } catch (AiServiceException ex) {
                    if (!cancelled.get()) listener.onError(ex);
                } catch (RuntimeException ex) {
                    if (!cancelled.get()) {
                        listener.onError(mapFailure(unwrap(ex)));
                    }
                }
            } finally {
                if (settled.compareAndSet(false, true)) {
                    bulkhead.release();
                    metrics.record(elapsedMillis(started),
                            failure != null || response == null
                                    || response.status() >= 500);
                    if (failure != null) {
                        circuitBreaker.onTransportFailure();
                    } else {
                        circuitBreaker.onReachable();
                    }
                }
            }
        }, runnable -> Thread.ofVirtual()
                .name("apiscope-ai-stream").start(runnable));
        return () -> {
            if (cancelled.compareAndSet(false, true)) {
                future.cancel(true);
                var response = activeResponse.get();
                if (response != null) response.closeAction().run();
                settleCancelled.run();
            }
        };
    }

    /** Error-body lines joined with a hard character cap. */
    private String readCapped(Stream<String> lines) {
        int cap = settings.maxResponseKb() * 1024;
        StringBuilder body = new StringBuilder();
        var iterator = lines.iterator();
        while (iterator.hasNext() && body.length() <= cap) {
            if (!body.isEmpty()) body.append('\n');
            body.append(iterator.next());
        }
        return body.length() > cap ? body.substring(0, cap)
                : body.toString();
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
        return requestOk(method, path, body, timeoutSeconds, true);
    }

    JsonNode requestOk(String method, String path, JsonNode body,
                       int timeoutSeconds, boolean triggerEmbeddedStart) {
        Result result = request(method, path, body, timeoutSeconds,
                triggerEmbeddedStart);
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
     * Idempotent calls (GET, document sync) retry transport failures
     * with exponential backoff + jitter; chat/mock/config never retry,
     * so a request is never silently duplicated.
     */
    Result request(String method, String path, JsonNode body,
                   int timeoutSeconds) {
        return request(method, path, body, timeoutSeconds, true);
    }

    Result request(String method, String path, JsonNode body,
                   int timeoutSeconds, boolean triggerEmbeddedStart) {
        boolean idempotent = "GET".equals(method)
                || "/documents/sync".equals(path);
        int maxAttempts = idempotent
                ? 1 + settings.resilience().retryMaxAttempts() : 1;
        AiServiceException lastFailure = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            long started = System.nanoTime();
            try {
                Result result = sendOnce(method, path, body, timeoutSeconds,
                        triggerEmbeddedStart);
                metrics.record(elapsedMillis(started),
                        result.status() >= 500);
                return result;
            } catch (AiServiceException ex) {
                metrics.record(elapsedMillis(started), true);
                lastFailure = ex;
                if (!idempotent || attempt == maxAttempts
                        || !isRetryable(ex)) {
                    throw ex;
                }
                metrics.retried();
                sleepBeforeRetry(attempt);
            }
        }
        throw lastFailure;
    }

    private Result sendOnce(String method, String path, JsonNode body,
                            int timeoutSeconds,
                            boolean triggerEmbeddedStart) {
        AiServiceTransport.Request httpRequest = newRequest(method, path,
                body, timeoutSeconds, triggerEmbeddedStart);
        AiCircuitBreaker.Permit permit = circuitBreaker.tryAcquirePermit();
        if (permit == null) {
            metrics.circuitBreakerRejected();
            throw AiServiceException.unavailable(null);
        }
        try {
            acquireBulkhead();
        } catch (AiServiceException ex) {
            // Bulkhead rejection must not leak the half-open probe.
            circuitBreaker.onAbandoned(permit);
            throw ex;
        }
        try {
            AiServiceTransport.Response response =
                    transport.send(httpRequest);
            circuitBreaker.onReachable();
            return new Result(response.status(), parseBody(response.body()));
        } catch (JdkAiServiceTransport.ResponseTooLargeException ex) {
            circuitBreaker.onReachable();
            throw new AiServiceException(502, "ai-service-error",
                    "The AI service sent more data than APIScope accepts "
                            + "(apiscope.ai-service.max-response-kb). "
                            + "Please try again.", ex);
        } catch (IOException ex) {
            circuitBreaker.onTransportFailure();
            throw mapFailure(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            circuitBreaker.onTransportFailure();
            throw AiServiceException.unavailable(ex);
        } catch (RuntimeException ex) {
            // A transport bug must neither leak the probe nor surface
            // as a raw stack trace to the UI.
            circuitBreaker.onTransportFailure();
            throw mapFailure(ex);
        } finally {
            bulkhead.release();
        }
    }

    private static boolean isRetryable(AiServiceException ex) {
        return AiServiceException.UNAVAILABLE_KIND.equals(ex.kind())
                || "ai-service-timeout".equals(ex.kind());
    }

    private void sleepBeforeRetry(int attempt) {
        var resilience = settings.resilience();
        long delay = resilience.retryInitialDelayMillis();
        for (int i = 1; i < attempt
                && delay < resilience.retryMaxDelayMillis(); i++) {
            delay = Math.min(resilience.retryMaxDelayMillis(),
                    Math.max(1, delay * 2));
        }
        delay = Math.min(resilience.retryMaxDelayMillis(), delay);
        long jitter = delay == 0 ? 0
                : java.util.concurrent.ThreadLocalRandom.current()
                        .nextLong(delay / 4 + 1);
        try {
            Thread.sleep(delay + jitter);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw AiServiceException.unavailable(ex);
        }
    }

    private void acquireBulkhead() {
        try {
            if (!bulkhead.tryAcquire(
                    settings.resilience().bulkheadWaitSeconds(),
                    java.util.concurrent.TimeUnit.SECONDS)) {
                metrics.bulkheadRejected();
                throw new AiServiceException(503,
                        AiServiceException.UNAVAILABLE_KIND,
                        "The AI service is busy with other requests right "
                                + "now. Please try again in a moment.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw AiServiceException.unavailable(ex);
        }
    }

    private static long elapsedMillis(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    private AiServiceTransport.Request newRequest(String path, JsonNode body,
                                                  int timeoutSeconds) {
        return newRequest("POST", path, body, timeoutSeconds, true);
    }

    private AiServiceTransport.Request newRequest(String method, String path,
                                                  JsonNode body,
                                                  int timeoutSeconds,
                                                  boolean triggerEmbeddedStart) {
        if (triggerEmbeddedStart) endpointProvider.ensureStarted();
        var endpoint = endpointProvider.snapshot();
        if (!endpoint.enabled()) throw AiServiceException.disabled();
        if (!endpoint.hasEndpoint()) {
            throw new AiServiceException(503,
                    AiServiceException.UNAVAILABLE_KIND,
                    endpoint.message() == null
                            ? AiServiceException.UNAVAILABLE_MESSAGE
                            : endpoint.message());
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("X-Correlation-ID",
                java.util.UUID.randomUUID().toString());
        if (endpoint.token() != null) {
            headers.put(TOKEN_HEADER, endpoint.token());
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
                URI.create(endpoint.baseUri() + "/internal/v1" + path),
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
        if (failure instanceof java.io.UncheckedIOException unchecked
                && unchecked.getCause()
                        instanceof JdkAiServiceTransport
                                .ResponseTooLargeException) {
            return new AiServiceException(502, "ai-service-error",
                    "The AI service sent more data than APIScope accepts "
                            + "(apiscope.ai-service."
                            + "max-stream-response-kb). Please try again.",
                    failure);
        }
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
        var endpoint = endpointProvider.snapshot();
        return Map.of("enabled", endpoint.enabled(),
                "mode", endpoint.mode().wireName(),
                "state", endpoint.state().wireName(),
                "baseUrlConfigured", endpoint.baseUri() != null,
                "tokenConfigured", endpoint.token() != null);
    }
}
