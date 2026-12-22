package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

/**
 * Executes JSON calls to the AI service for {@link AiServiceClient}:
 * request building, bulkhead, circuit breaker, idempotent-only
 * retries with backoff/jitter, metrics and correlation IDs. Owns the
 * breaker/metrics/bulkhead state (the streaming path in the client
 * settles the same state through the package-private accessors).
 * Extracted from the client unchanged; the client is the facade.
 */
final class AiServiceRequestExecutor {

    private final ApiScopeProperties.AiService settings;
    private final ObjectMapper mapper;
    private final AiServiceTransport transport;
    private final AiServiceEndpointProvider endpointProvider;
    private final AiServiceErrorMapper errors;
    private final AiCircuitBreaker circuitBreaker;
    private final AiServiceMetrics metrics = new AiServiceMetrics();
    private final Semaphore bulkhead;

    AiServiceRequestExecutor(ApiScopeProperties.AiService settings,
                             ObjectMapper mapper,
                             AiServiceTransport transport,
                             AiServiceEndpointProvider endpointProvider,
                             AiServiceErrorMapper errors) {
        this.settings = settings;
        this.mapper = mapper;
        this.transport = transport;
        this.endpointProvider = endpointProvider;
        this.errors = errors;
        this.circuitBreaker = new AiCircuitBreaker(settings.resilience());
        this.bulkhead = new Semaphore(
                settings.resilience().maxConcurrentCalls(), true);
    }

    AiCircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    AiServiceMetrics metrics() {
        return metrics;
    }

    Semaphore bulkhead() {
        return bulkhead;
    }

    /** Streaming send for the client's chat-stream path. */
    java.util.concurrent.CompletableFuture<
            AiServiceTransport.StreamResponse> sendStream(
            AiServiceTransport.Request request) {
        return transport.sendStream(request);
    }


    /** Like {@link #request} but a non-2xx answer becomes an exception. */
    JsonNode requestOk(String method, String path, JsonNode body,
                       int timeoutSeconds) {
        return requestOk(method, path, body, timeoutSeconds, true);
    }

    JsonNode requestOk(String method, String path, JsonNode body,
                       int timeoutSeconds, boolean triggerEmbeddedStart) {
        AiServiceClient.Result result = request(method, path, body,
                timeoutSeconds,
                triggerEmbeddedStart);
        if (result.status() >= 200 && result.status() < 300) {
            return result.body();
        }
        throw new AiServiceException(result.status(),
                AiServiceErrorMapper.kindOf(result.body()),
                AiServiceErrorMapper.errorMessage(result.body(),
                        "The AI service could not complete "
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
    AiServiceClient.Result request(String method, String path, JsonNode body,
                   int timeoutSeconds) {
        return request(method, path, body, timeoutSeconds, true);
    }

    AiServiceClient.Result request(String method, String path, JsonNode body,
                   int timeoutSeconds, boolean triggerEmbeddedStart) {
        return request(method, path, body, timeoutSeconds,
                triggerEmbeddedStart, true);
    }

    /**
     * As above; {@code allowRetry=false} forces a single attempt even
     * for idempotent calls (the status/index GET: polling must stay
     * cheap and must not multiply load on a struggling service).
     */
    AiServiceClient.Result request(String method, String path, JsonNode body,
                   int timeoutSeconds, boolean triggerEmbeddedStart,
                   boolean allowRetry) {
        boolean idempotent = "GET".equals(method)
                || "/documents/sync".equals(path);
        int maxAttempts = idempotent && allowRetry
                ? 1 + settings.resilience().retryMaxAttempts() : 1;
        AiServiceException lastFailure = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            long started = System.nanoTime();
            try {
                AiServiceClient.Result result = sendOnce(method, path, body, timeoutSeconds,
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

    private AiServiceClient.Result sendOnce(String method, String path, JsonNode body,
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
            circuitBreaker.onReachable(permit);
            return new AiServiceClient.Result(response.status(),
                        errors.parseBody(response.body()));
        } catch (JdkAiServiceTransport.ResponseTooLargeException ex) {
            circuitBreaker.onReachable(permit);
            throw new AiServiceException(502, "ai-service-error",
                    "The AI service sent more data than APIScope accepts "
                            + "(apiscope.ai-service.max-response-kb). "
                            + "Please try again.", ex);
        } catch (IOException ex) {
            circuitBreaker.onTransportFailure(permit);
            throw errors.mapFailure(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            circuitBreaker.onTransportFailure(permit);
            throw AiServiceException.unavailable(ex);
        } catch (RuntimeException ex) {
            // A transport bug must neither leak the probe nor surface
            // as a raw stack trace to the UI.
            circuitBreaker.onTransportFailure(permit);
            throw errors.mapFailure(ex);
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

    void acquireBulkhead() {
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

    static long elapsedMillis(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    AiServiceTransport.Request newRequest(String path, JsonNode body,
                                                  int timeoutSeconds) {
        return newRequest("POST", path, body, timeoutSeconds, true);
    }

    AiServiceTransport.Request newRequest(String method, String path,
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
            headers.put(AiServiceClient.TOKEN_HEADER, endpoint.token());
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
}
