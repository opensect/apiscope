package com.apiscope.flow.testing;

import com.apiscope.flow.model.FlowRequest;
import com.apiscope.flow.url.FlowUrlBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import javax.net.ssl.SSLException;

/**
 * Synchronous API-testing execution against the host app itself, reusing
 * the Flow Tracer's guarded path: {@link FlowUrlBuilder} pins scheme, host
 * and port to this application (user input can never redirect the call to
 * another host, cloud metadata included), {@link TestingHeaderPolicy}
 * allowlists headers, the {@link RestClient} carries connect/read timeouts
 * and does not follow redirects, and the response body is streamed with a
 * hard size cap. Target 4xx/5xx answers are results, not exceptions.
 */
public class DefaultTestingExecutor implements TestingExecutor,
        ApplicationListener<WebServerInitializedEvent> {

    private static final Logger log = LoggerFactory.getLogger(DefaultTestingExecutor.class);

    /** Methods the tester will execute. TRACE/CONNECT are deliberately excluded. */
    static final Set<String> ALLOWED_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    static final int MAX_REQUEST_BODY_CHARS = 100_000;
    static final int MAX_PARAMS = 100;
    static final int MAX_HEADERS = 50;
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_CONCURRENT_EXECUTIONS = 8;

    /** Default overall execution deadline (connect + headers + body). */
    static final long DEFAULT_EXECUTION_TIMEOUT_MS = 60_000L;

    private final RestClient restClient;
    private final FlowUrlBuilder urlBuilder;
    private final int maxRequestBodyChars;
    private final int maxResponseBytes;
    private final long executionTimeoutMs;
    private final Semaphore executionPermits = new Semaphore(MAX_CONCURRENT_EXECUTIONS);

    public DefaultTestingExecutor(RestClient restClient, FlowUrlBuilder urlBuilder) {
        this(restClient, urlBuilder, MAX_REQUEST_BODY_CHARS, MAX_RESPONSE_BYTES);
    }

    /** Limits come from {@code apiscope.testing.*} properties (see auto-configuration). */
    public DefaultTestingExecutor(RestClient restClient, FlowUrlBuilder urlBuilder,
                                  int maxRequestBodyChars, int maxResponseBytes) {
        this(restClient, urlBuilder, maxRequestBodyChars, maxResponseBytes,
                DEFAULT_EXECUTION_TIMEOUT_MS);
    }

    public DefaultTestingExecutor(RestClient restClient, FlowUrlBuilder urlBuilder,
                                  int maxRequestBodyChars, int maxResponseBytes,
                                  long executionTimeoutMs) {
        this.restClient = restClient;
        this.urlBuilder = urlBuilder;
        // Clamp operator values so a negative/overflow setting can
        // never disable the caps or break execution.
        this.maxRequestBodyChars = maxRequestBodyChars <= 0
                ? MAX_REQUEST_BODY_CHARS
                : Math.min(1_000_000, maxRequestBodyChars);
        this.maxResponseBytes = maxResponseBytes <= 0
                ? MAX_RESPONSE_BYTES
                : Math.min(8 * 1024 * 1024, maxResponseBytes);
        this.executionTimeoutMs = executionTimeoutMs <= 0
                ? DEFAULT_EXECUTION_TIMEOUT_MS
                : Math.max(1_000L, Math.min(300_000L, executionTimeoutMs));
    }

    /** The URL builder is not a bean here, so forward server coordinates to it. */
    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        urlBuilder.onApplicationEvent(event);
    }

    @Override
    public TestingExecuteResponse execute(TestingExecuteRequest request) {
        String method = validate(request);
        URI target = urlBuilder.build(new FlowRequest(method, request.path(),
                request.pathParams(), request.queryParams(), null, null));
        Map<String, String> headers = TestingHeaderPolicy.filterRequestHeaders(request.headers());

        if (!executionPermits.tryAcquire()) {
            throw new TestingExecutionException("busy",
                    "Too many test requests are already running; try again shortly.");
        }
        long start = System.nanoTime();
        try {
            RestClient.RequestBodySpec spec = restClient
                    .method(HttpMethod.valueOf(method))
                    .uri(target);
            headers.forEach(spec::header);
            if (BODY_METHODS.contains(method)
                    && request.body() != null && !request.body().isEmpty()) {
                if (headers.keySet().stream().noneMatch("content-type"::equalsIgnoreCase)) {
                    spec = spec.header("Content-Type", "application/json");
                }
                spec = spec.body(request.body());
            }
            long deadlineMs = System.currentTimeMillis() + executionTimeoutMs;
            Captured captured = spec.exchange((httpRequest, httpResponse) -> {
                Charset charset = charsetOf(httpResponse.getHeaders().getContentType());
                try (InputStream body = httpResponse.getBody()) {
                    // Overall deadline (M7), enforced per chunk so a
                    // slow-trickle body cannot reset its way past it.
                    java.io.ByteArrayOutputStream buffer =
                            new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    boolean truncated = false;
                    int read;
                    while ((read = body.read(chunk)) >= 0) {
                        if (System.currentTimeMillis() > deadlineMs) {
                            throw new java.io.IOException(
                                    "testing execution deadline exceeded");
                        }
                        int room = maxResponseBytes + 1 - buffer.size();
                        if (read > room) {
                            buffer.write(chunk, 0, Math.max(0, room));
                            truncated = true;
                            break;
                        }
                        buffer.write(chunk, 0, read);
                        if (buffer.size() > maxResponseBytes) {
                            truncated = true;
                            break;
                        }
                    }
                    byte[] bytes = buffer.toByteArray();
                    int length = Math.min(bytes.length, maxResponseBytes);
                    return new Captured(httpResponse.getStatusCode().value(),
                            TestingHeaderPolicy.filterResponseHeaders(httpResponse.getHeaders()),
                            new String(bytes, 0, length, charset), truncated);
                }
            });
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            return new TestingExecuteResponse(captured.status(), durationMs,
                    captured.headers(), captured.body(), captured.truncated());
        } catch (ResourceAccessException ex) {
            throw classify(ex);
        } finally {
            executionPermits.release();
        }
    }

    /** Validates method/path/params/body sizes; returns the normalized method. */
    private String validate(TestingExecuteRequest request) {
        if (request == null) throw new IllegalArgumentException("request body is required");
        if (request.httpMethod() == null || request.httpMethod().isBlank()) {
            throw new IllegalArgumentException("httpMethod is required");
        }
        String method = request.httpMethod().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(method)) {
            throw new IllegalArgumentException("Unsupported httpMethod: " + request.httpMethod());
        }
        if (request.path() == null || request.path().isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        checkSize(request.pathParams(), "pathParams");
        checkSize(request.queryParams(), "queryParams");
        if (request.headers() != null && request.headers().size() > MAX_HEADERS) {
            throw new IllegalArgumentException("Too many headers (max " + MAX_HEADERS + ")");
        }
        // Consistent with Flow Tracer (M7): a body on GET/HEAD/OPTIONS
        // is rejected plainly instead of being silently dropped (or,
        // with the JDK client, silently turning the call into a POST).
        if (request.body() != null && !request.body().isEmpty()
                && !BODY_METHODS.contains(method)) {
            throw new IllegalArgumentException(method
                    + " requests cannot carry a body in API Testing; "
                    + "remove the body or use POST/PUT/PATCH/DELETE.");
        }
        if (request.body() != null && request.body().length() > maxRequestBodyChars) {
            throw new IllegalArgumentException(
                    "Request body is too large (max " + maxRequestBodyChars + " characters)");
        }
        return method;
    }

    private void checkSize(Map<String, String> params, String what) {
        if (params != null && params.size() > MAX_PARAMS) {
            throw new IllegalArgumentException("Too many " + what + " (max " + MAX_PARAMS + ")");
        }
    }

    /** Maps transport failures to the contract's connection/timeout kinds. */
    private TestingExecutionException classify(ResourceAccessException ex) {
        log.warn("API testing execution failed: {}", ex.getClass().getSimpleName());
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException
                    || (cause.getMessage() != null
                            && cause.getMessage().contains("deadline exceeded"))) {
                return new TestingExecutionException("timeout",
                        "Your app did not respond in time. It may be busy or stuck "
                                + "on a slow operation — try again, or check the server logs.");
            }
            if (cause instanceof ConnectException || cause instanceof UnknownHostException
                    || cause instanceof SSLException) {
                return new TestingExecutionException("connection",
                        "Could not connect to your app. Check that it is still "
                                + "running, then try again.");
            }
        }
        return new TestingExecutionException("connection",
                "The test request could not be completed. Check that your app "
                        + "is running, then try again.");
    }

    private Charset charsetOf(MediaType contentType) {
        return contentType != null && contentType.getCharset() != null
                ? contentType.getCharset() : StandardCharsets.UTF_8;
    }

    private record Captured(int status, Map<String, String> headers,
                            String body, boolean truncated) {}
}
