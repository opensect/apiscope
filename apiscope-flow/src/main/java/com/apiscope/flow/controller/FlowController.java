package com.apiscope.flow.controller;

import com.apiscope.flow.executor.FlowExecutorService;
import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.guard.FlowGuardSettings;
import com.apiscope.flow.guard.LoopbackAccessGuard;
import com.apiscope.flow.guard.MutatingAccessGuard;
import com.apiscope.flow.model.FlowRequest;
import com.apiscope.flow.spi.TraceEmitterProvider;
import com.apiscope.flow.url.FlowUrlBuilder;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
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
 *             { "error": "...", "kind": "..." } — HTTP 400 for an invalid method/path,
 *                                       HTTP 403 for a remote, unauthenticated caller
 *
 * GET /apiscope/api/flow/trace/{traceId}
 *   Produces: text/event-stream
 *   Events:
 *     event: step   data: { TraceEvent JSON }    — one per intercepted method call
 *     event: done   data: { FlowDoneEvent JSON } — final HTTP result
 *     event: error  data: { "message": "..." }   — network / fatal error
 * </pre>
 *
 * <p>Security: execute makes the server issue HTTP requests to itself, so it
 * is protected by default — loopback caller, valid
 * {@code X-ApiScope-Admin-Token} header, or a logged-in user — unless
 * {@code apiscope.flow.allow-remote-access=true} is set (only safe behind
 * the host app's own authentication/firewall). The trace stream is
 * read-only and keeps the stricter loopback-only check (the admin token,
 * login and allow-remote-access opt-out do not broaden trace-read
 * access); {@code X-Forwarded-For} is honoured only from proxies listed
 * in {@code apiscope.rate-limit.trusted-proxies}.
 */
@RestController
@Conditional(EnabledConditions.FlowEnabled.class)
@RequestMapping("/apiscope/api/flow")
public class FlowController {

    private static final Logger log = LoggerFactory.getLogger(FlowController.class);

    /** Methods the tracer will execute. TRACE/CONNECT are deliberately excluded. */
    private static final Set<String> ALLOWED_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    private final TraceEmitterProvider emitterProvider;
    private final FlowExecutorService  executor;
    private final FlowUrlBuilder       urlBuilder;
    private final MutatingAccessGuard  executeGuard;
    private final LoopbackAccessGuard  loopbackGuard;

    @Autowired
    public FlowController(TraceEmitterProvider emitterProvider,
                          FlowExecutorService executor,
                          FlowUrlBuilder urlBuilder,
                          Environment environment) {
        this(emitterProvider, executor, urlBuilder,
                FlowGuardSettings.fromEnvironment(environment));
    }

    public FlowController(TraceEmitterProvider emitterProvider,
                          FlowExecutorService executor,
                          FlowUrlBuilder urlBuilder,
                          FlowGuardSettings guardSettings) {
        this.emitterProvider = emitterProvider;
        this.executor = executor;
        this.urlBuilder = urlBuilder;
        this.executeGuard = new MutatingAccessGuard("Flow tracer", guardSettings);
        // Reads never honour allow-remote-access (execute-only opt-out);
        // the trusted-proxy list is shared with the execute guard.
        this.loopbackGuard = new LoopbackAccessGuard(
                "Flow tracer", guardSettings.trustedProxies());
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
        if (!executeGuard.isCallerAllowed(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", executeGuard.rejectionMessage(),
                            "kind", "forbidden"));
        }

        URI targetUri;
        try {
            validateMethod(request);
            targetUri = urlBuilder.build(request);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", e.getMessage() != null
                                    ? e.getMessage() : "Invalid request",
                            "kind", "invalid-request"));
        } catch (IllegalStateException e) {
            // Server coordinates not known yet etc.: same error shape,
            // plain English, no internal detail.
            log.warn("Flow execute unavailable: {}", e.toString());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Flow Tracer is not ready yet — "
                            + "the app may still be starting. Try again shortly.",
                            "kind", "unavailable"));
        }

        // W3C trace ID (32 hex) so the live SSE trace and the distributed
        // trace view share one identifier.
        String traceId = com.apiscope.flow.tracing.TraceParent.newTraceId();
        try {
            emitterProvider.register(traceId);
        } catch (IllegalStateException e) {
            // Registry hard cap: plain-English refusal, no execution.
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", e.getMessage() != null
                            ? e.getMessage()
                            : "Too many flow traces are already running. "
                                    + "Try again shortly.",
                            "kind", "busy"));
        }
        try {
            executor.executeAsync(traceId, request, targetUri);
        } catch (Throwable t) {
            // Never leave an orphan registry entry behind.
            emitterProvider.remove(traceId);
            log.warn("Flow execute could not start: {}", t.toString());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Flow execution could not be "
                            + "started. Try again shortly.",
                            "kind", "unavailable"));
        }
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
        FlowExecutorService.validateBodyAndAuth(
                method.trim().toUpperCase(Locale.ROOT), request);
    }
}
