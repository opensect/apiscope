package com.apiscope.flow.executor;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.model.FlowDoneEvent;
import com.apiscope.flow.model.FlowRequest;
import com.apiscope.flow.spi.TraceEventSink;
import com.apiscope.flow.tracing.TraceContext;
import com.apiscope.flow.tracing.TargetAuthority;
import com.apiscope.flow.tracing.TraceParent;
import com.apiscope.flow.tracing.TracingService;
import com.apiscope.flow.url.FlowUrlBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * Executes a traced API request on a virtual thread so the main request thread
 * returns the {@code traceId} to the browser immediately.
 *
 * <p>Flow:
 * <ol>
 *   <li>Fires the HTTP call via {@link RestClient} with the {@code X-Flow-Trace-Id} header
 *       so that {@code FlowAspect} can correlate intercepted method calls to this trace.
 *       The target {@link URI} is built (and validated) by {@link FlowUrlBuilder};
 *       the controller builds it synchronously so invalid requests get HTTP 400
 *       instead of an async error after a 202.</li>
 *   <li>On completion pushes a {@link FlowDoneEvent} via {@link com.apiscope.flow.spi.TraceEventSink}.</li>
 *   <li>On failure pushes an error event instead — including for {@link Error}s,
 *       so the SSE client never hangs waiting for a terminal event.</li>
 * </ol>
 *
 * <p>Error responses (4xx/5xx) are NOT thrown as exceptions — we always want the
 * full response body and status code in the final event.
 *
 * <p>Resource bounds: at most {@link #MAX_CONCURRENT_EXECUTIONS} executions run
 * at once (further requests fail fast with an error event rather than queueing
 * unbounded virtual threads), connect/read timeouts are configured on the
 * {@code RestClient} bean (below the 60 s SSE timeout), and the captured
 * response body is streamed with a {@link #MAX_RESPONSE_BYTES} cap instead of
 * being loaded whole into memory.
 */
public class FlowExecutorService {

    private static final Logger log = LoggerFactory.getLogger(FlowExecutorService.class);

    private static final Set<String> BODY_METHODS =
            Set.of("POST", "PUT", "PATCH", "DELETE");

    /** Methods the tracer will execute; TRACE/CONNECT are excluded. */
    private static final Set<String> ALLOWED_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    /** Default overall execution deadline (connect + headers + body). */
    static final long DEFAULT_EXECUTION_TIMEOUT_MS = 50_000L;

    /** Maximum simultaneous traced executions; excess requests fail fast. */
    private static final int MAX_CONCURRENT_EXECUTIONS = 8;

    /** Maximum captured response-body size (256 KB); longer bodies are truncated. */
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;

    private final TraceEventSink sink;
    private final FlowUrlBuilder urlBuilder;
    private final RestClient     restClient;
    private final FlowAspect     flowAspect;
    private final ObjectProvider<TracingService> tracingServiceProvider;
    private final long           executionTimeoutMs;
    private final Semaphore      executionPermits = new Semaphore(MAX_CONCURRENT_EXECUTIONS);

    public FlowExecutorService(TraceEventSink sink, FlowUrlBuilder urlBuilder, RestClient restClient,
                               FlowAspect flowAspect,
                               ObjectProvider<TracingService> tracingServiceProvider) {
        this(sink, urlBuilder, restClient, flowAspect, tracingServiceProvider,
                DEFAULT_EXECUTION_TIMEOUT_MS);
    }

    /** Deadline from {@code apiscope.flow.execution-timeout-seconds}. */
    public FlowExecutorService(TraceEventSink sink, FlowUrlBuilder urlBuilder, RestClient restClient,
                               FlowAspect flowAspect,
                               ObjectProvider<TracingService> tracingServiceProvider,
                               long executionTimeoutMs) {
        this.sink        = sink;
        this.urlBuilder  = urlBuilder;
        this.restClient  = restClient;
        this.flowAspect  = flowAspect;
        this.tracingServiceProvider = tracingServiceProvider;
        // Clamp so a bad setting can neither disable the deadline nor
        // outlive the 60 s SSE stream by much.
        this.executionTimeoutMs = executionTimeoutMs <= 0
                ? DEFAULT_EXECUTION_TIMEOUT_MS
                : Math.max(1_000L, Math.min(55_000L, executionTimeoutMs));
    }

    /**
     * Starts execution on a virtual thread against a pre-validated target URI.
     * Returns immediately.
     *
     * @param traceId   UUID that ties SSE events together; already registered via
     *                  {@link com.apiscope.flow.spi.TraceEmitterProvider#register}.
     * @param request   The API request to execute.
     * @param targetUri Validated target URI from {@link FlowUrlBuilder#build}.
     */
    public void executeAsync(String traceId, FlowRequest request, URI targetUri) {
        try {
            Thread.ofVirtual()
                  .name("flow-tracer-" + traceId)
                  .start(() -> execute(traceId, request, targetUri));
        } catch (Throwable t) {
            // Thread start failed: terminate the registered trace instead
            // of leaving an orphan registry entry / hanging SSE client.
            log.warn("Flow [{}] could not start execution: {}", traceId, t.toString());
            pushErrorQuietly(traceId,
                    "Flow execution could not be started. Try again shortly.");
            clearStepCountQuietly(traceId);
            if (t instanceof VirtualMachineError fatal) throw fatal;
        }
    }

    // ── Private ───────────────────────────────────────────────────────────────

    private void execute(String traceId, FlowRequest request, URI prebuiltUri) {
        long start = System.currentTimeMillis();
        boolean permitAcquired = false;
        TracingService tracing = null;
        TraceContext clientContext = null;
        String methodForSpan = null;
        URI targetForSpan = null;

        try {
            if (!executionPermits.tryAcquire()) {
                pushErrorQuietly(traceId,
                        "Too many concurrent flow executions (max " + MAX_CONCURRENT_EXECUTIONS
                                + "); try again shortly");
                return;
            }
            permitAcquired = true;

            if (request == null || request.httpMethod() == null || request.httpMethod().isBlank()) {
                throw new IllegalArgumentException("httpMethod is required");
            }
            String method = request.httpMethod().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_METHODS.contains(method)) {
                throw new IllegalArgumentException(
                        "Unsupported httpMethod: " + request.httpMethod());
            }
            validateBodyAndAuth(method, request);
            URI targetUri = prebuiltUri != null ? prebuiltUri : urlBuilder.build(request);
            // Defence in depth (C1): even a pre-built URI is re-checked
            // so the inner request can never reach /apiscope/** or
            // /actuator/** or recurse into execute.
            urlBuilder.assertNotBlockedTarget(targetUri);
            // Method only: a raw path can carry secrets in its segments.
            log.debug("Flow [{}] → {}", traceId, method);

            // Propagate W3C trace context so downstream services join
            // this trace; the client span is recorded after the call.
            tracing = tracingServiceProvider.getIfAvailable();
            methodForSpan = method;
            targetForSpan = targetUri;
            RestClient.RequestBodySpec spec = restClient
                    .method(HttpMethod.valueOf(method))
                    .uri(targetUri)
                    .header(FlowAspect.TRACE_HEADER, traceId);
            if (tracing != null && TraceParent.isValidTraceId(traceId)) {
                clientContext = new TraceContext(traceId, TraceParent.newSpanId(), null,
                        tracing.isSampled(traceId), null);
                spec = spec.header(TraceParent.HEADER, clientContext.traceparent());
            }

            if (request.authorizationHeader() != null && !request.authorizationHeader().isBlank()) {
                spec = spec.header("Authorization", request.authorizationHeader());
            }

            // Body semantics match API Testing: a body is sent exactly
            // as supplied (DELETE included); an empty body sends no
            // body and no Content-Type instead of inventing "{}".
            if (request.body() != null && !request.body().isEmpty()) {
                spec = spec.header("Content-Type", "application/json")
                        .body(request.body());
            }

            // exchange() (unlike retrieve()) never throws for 4xx/5xx and lets
            // us stream the body with a hard size cap.
            long deadlineMs = start + executionTimeoutMs;
            CapturedResponse response = spec.exchange((httpRequest, httpResponse) -> {
                int status = httpResponse.getStatusCode().value();
                Charset charset = charsetOf(httpResponse.getHeaders().getContentType());
                try (InputStream body = httpResponse.getBody()) {
                    // Overall deadline (M7): a slow-trickle body resets
                    // the socket read timeout on every byte, so the cap
                    // is enforced chunk by chunk against the deadline.
                    java.io.ByteArrayOutputStream captured =
                            new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    boolean truncated = false;
                    int read;
                    while ((read = body.read(chunk)) >= 0) {
                        if (System.currentTimeMillis() > deadlineMs) {
                            throw new java.io.IOException(
                                    "flow execution deadline exceeded");
                        }
                        int room = MAX_RESPONSE_BYTES + 1 - captured.size();
                        if (read > room) {
                            captured.write(chunk, 0, Math.max(0, room));
                            truncated = true;
                            break;
                        }
                        captured.write(chunk, 0, read);
                        if (captured.size() > MAX_RESPONSE_BYTES) {
                            truncated = true;
                            break;
                        }
                    }
                    byte[] bytes = captured.toByteArray();
                    int length = Math.min(bytes.length, MAX_RESPONSE_BYTES);
                    String text = new String(bytes, 0, length, charset);
                    if (truncated) {
                        text += "\n… [response truncated at " + (MAX_RESPONSE_BYTES / 1024) + " KB]";
                    }
                    return new CapturedResponse(status, text);
                }
            });

            if (tracing != null && clientContext != null) {
                tracing.recordClientSpan(clientContext, method, TargetAuthority.of(targetUri),
                        response.status(), null, start, System.currentTimeMillis());
            }
            long totalMs   = System.currentTimeMillis() - start;
            int  stepCount = flowAspect.getAndClearStepCount(traceId);

            pushDoneQuietly(traceId, new FlowDoneEvent(
                    traceId,
                    response.status(),
                    response.body(),
                    totalMs,
                    response.status() >= 200 && response.status() < 300,
                    stepCount
            ));

        } catch (Throwable ex) {
            // Catch Throwable, not just Exception: an Error must still produce
            // a terminal SSE event and cleanup, or the client hangs and the
            // registry/step-counter entries leak.
            log.warn("Flow [{}] executor error: {}", traceId, ex.toString());
            // Transport failures still get a client span (error status),
            // like the RestTemplate/WebClient interceptors record.
            if (tracing != null && clientContext != null) {
                try {
                    tracing.recordClientSpan(clientContext, methodForSpan,
                            TargetAuthority.of(targetForSpan), 0,
                            ex.getClass().getSimpleName(), start,
                            System.currentTimeMillis());
                } catch (Throwable ignored) {
                    // Span recording must not mask the real error.
                }
            }
            pushErrorQuietly(traceId, errorMessageOf(ex));
            if (ex instanceof VirtualMachineError fatal) {
                throw fatal;
            }
            if (ex instanceof ThreadDeath death) {
                throw death;
            }
        } finally {
            if (permitAcquired) {
                executionPermits.release();
            }
            // Always clear the step counter — success, failure or Error — so
            // failed traces cannot leak entries. Idempotent after the success
            // path already read-and-cleared it.
            clearStepCountQuietly(traceId);
        }
    }

    /**
     * Reject inputs that would otherwise be silently dropped or smuggled:
     * a body on a method that cannot carry one here (GET/HEAD/OPTIONS —
     * the JDK client would silently turn GET-with-body into POST), and
     * an Authorization value with line breaks/control chars or absurd
     * length (header injection).
     */
    public static void validateBodyAndAuth(String method, FlowRequest request) {
        boolean hasBody = request.body() != null && !request.body().isEmpty();
        if (hasBody && !BODY_METHODS.contains(method)) {
            throw new IllegalArgumentException(method
                    + " requests cannot carry a body in Flow Tracer; "
                    + "remove the body or use POST/PUT/PATCH/DELETE.");
        }
        String auth = request.authorizationHeader();
        if (auth != null && !auth.isBlank()) {
            if (auth.length() > 8192) {
                throw new IllegalArgumentException(
                        "Authorization header is too long (max 8192 characters).");
            }
            for (int i = 0; i < auth.length(); i++) {
                char c = auth.charAt(i);
                if (c < 0x20 || c == 0x7F) {
                    throw new IllegalArgumentException(
                            "Authorization header must not contain line breaks "
                                    + "or control characters.");
                }
            }
        }
    }

    private Charset charsetOf(MediaType contentType) {
        if (contentType != null && contentType.getCharset() != null) {
            return contentType.getCharset();
        }
        return StandardCharsets.UTF_8;
    }

    /**
     * UI-facing error text. Validation messages (about the user's own
     * input) pass through; transport/internal failures are summarized
     * without raw exception messages, which can contain URLs and paths.
     */
    private String errorMessageOf(Throwable ex) {
        if (ex instanceof IllegalArgumentException && ex.getMessage() != null) {
            String message = ex.getMessage();
            return message.length() <= 500 ? message : message.substring(0, 500) + "…";
        }
        return "Flow execution failed (" + ex.getClass().getSimpleName()
                + "). Check that your app is running and see the server logs for details.";
    }

    private void pushDoneQuietly(String traceId, FlowDoneEvent event) {
        try {
            sink.pushDone(traceId, event);
        } catch (Throwable t) {
            log.warn("Flow [{}] failed to push done event: {}", traceId, t.toString());
        }
    }

    private void pushErrorQuietly(String traceId, String message) {
        try {
            sink.pushError(traceId, message);
        } catch (Throwable t) {
            log.warn("Flow [{}] failed to push error event: {}", traceId, t.toString());
        }
    }

    private void clearStepCountQuietly(String traceId) {
        try {
            flowAspect.getAndClearStepCount(traceId);
        } catch (Throwable t) {
            log.debug("Flow [{}] failed to clear step counter: {}", traceId, t.toString());
        }
    }

    private record CapturedResponse(int status, String body) {}
}
