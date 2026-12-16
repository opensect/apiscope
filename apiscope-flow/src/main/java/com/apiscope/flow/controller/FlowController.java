package com.apiscope.flow.controller;

import com.apiscope.flow.executor.FlowExecutorService;
import com.apiscope.flow.guard.LoopbackAccessGuard;
import com.apiscope.flow.model.FlowRequest;
import com.apiscope.flow.spi.TraceEmitterProvider;
import com.apiscope.flow.url.FlowUrlBuilder;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Exposes the Flow Tracer API used by the React frontend.
 *
 * <h2>Endpoints</h2>
 * <pre>
 * POST /apiscope/api/flow/execute
 *   Body:     FlowRequest  { httpMethod, path, pathParams, body }
 *   Response: { "traceId": "&lt;32-hex W3C trace id&gt;" }   — returned immediately (async execution)
 *             { "error": "..." }      — HTTP 400 for an invalid method/path,
 *                                       HTTP 403 for a non-loopback caller
 *
 * GET /apiscope/api/flow/trace/{traceId}
 *   Produces: text/event-stream
 *   Events:
 *     event: step   data: { TraceEvent JSON }    — one per intercepted method call
 *     event: done   data: { FlowDoneEvent JSON } — final HTTP result
 *     event: error  data: { "message": "..." }   — network / fatal error
 * </pre>
 *
 * <p>Security: these endpoints make the server issue HTTP requests to itself
 * and stream method arguments/results/SQL, and the module has no
 * authentication of its own. They are therefore restricted to loopback
 * callers by default; set {@code apiscope.flow.allow-remote-access=true} only
 * when the host application provides its own authentication/authorization in
 * front of {@code /apiscope/api/flow/**}. The check uses the connection's
 * remote address only — {@code X-Forwarded-For} is deliberately not trusted,
 * so behind a same-host reverse proxy every caller looks like loopback and
 * the proxy/host app must enforce access control.
 */
@RestController
@RequestMapping("/apiscope/api/flow")
public class FlowController {

    private static final Logger log = LoggerFactory.getLogger(FlowController.class);

    /** Methods the tracer will execute. TRACE/CONNECT are deliberately excluded. */
    private static final Set<String> ALLOWED_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    private final TraceEmitterProvider emitterProvider;
    private final FlowExecutorService  executor;
    private final FlowUrlBuilder       urlBuilder;
    private final LoopbackAccessGuard  loopbackGuard;

    public FlowController(TraceEmitterProvider emitterProvider,
                          FlowExecutorService executor,
                          FlowUrlBuilder urlBuilder,
                          @Value("${apiscope.flow.allow-remote-access:false}") boolean allowRemoteAccess) {
        this.emitterProvider = emitterProvider;
        this.executor = executor;
        this.urlBuilder = urlBuilder;
        this.loopbackGuard = new LoopbackAccessGuard(allowRemoteAccess, "Flow tracer");
    }

    /**
     * Starts an async traced execution.
     * Returns the {@code traceId} immediately so the frontend can open the SSE stream
     * before (or concurrently with) the execution starting.
     *
     * <p>The method and path are validated synchronously (including building
     * the target URI) so invalid requests fail with HTTP 400 here instead of
     * an async error event after a misleading 202.
     */
    @PostMapping("/execute")
    public ResponseEntity<Map<String, String>> execute(@RequestBody FlowRequest request,
                                                       HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", loopbackGuard.rejectionMessage()));
        }

        URI targetUri;
        try {
            validateMethod(request);
            targetUri = urlBuilder.build(request);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Invalid request"));
        }

        // W3C trace ID (32 hex) so the live SSE trace and the distributed
        // trace view share one identifier.
        String traceId = com.apiscope.flow.tracing.TraceParent.newTraceId();
        emitterProvider.register(traceId);
        executor.executeAsync(traceId, request, targetUri);
        return ResponseEntity.accepted().body(Map.of("traceId", traceId));
    }

    @GetMapping(value = "/trace/{traceId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter trace(@PathVariable String traceId, HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    loopbackGuard.rejectionMessage());
        }
        return emitterProvider.attach(traceId);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void validateMethod(FlowRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request body is required");
        }
        String method = request.httpMethod();
        if (method == null || method.isBlank()) {
            throw new IllegalArgumentException("httpMethod is required");
        }
        if (!ALLOWED_METHODS.contains(method.trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported httpMethod: " + method);
        }
        if (request.path() == null || request.path().isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        if (request.path().length() > 500) {
            throw new IllegalArgumentException("path is too long");
        }
        if (request.body() != null && request.body().length() > 100_000) {
            throw new IllegalArgumentException("Request body is too large (max 100000 characters)");
        }
        if ((request.pathParams() != null && request.pathParams().size() > 100)
                || (request.queryParams() != null && request.queryParams().size() > 100)) {
            throw new IllegalArgumentException("Too many parameters (max 100)");
        }
    }
}
