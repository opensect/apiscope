package com.apiscope.flow.tracing;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.sql.SqlCapture;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Creates a server span for traced inbound requests: those carrying a
 * valid {@code traceparent} header (trace started in another service)
 * or the Flow Tracer's trace header naming a trace that is actually
 * registered and active. When {@code recordAllRequests} is on
 * ({@code apiscope.graph.record-all-requests}, default true) ordinary
 * traffic also starts a trace — sampling still applies — so the Graph
 * topology view has live data; turn it off to keep the original
 * header-only behaviour. APIScope's own endpoints (including the
 * Actuator and static assets
 * never create server spans; the exclusion check runs on the decoded
 * path Spring routes on, so {@code /%61piscope/...} cannot slip past.
 *
 * <p>The trace context is pushed for the request duration so method
 * (aspect), SQL and outbound client spans join the same trace. All
 * tracing work is failure-isolated; the host request always proceeds.
 * For async requests the server span is recorded from an
 * {@link AsyncListener} on completion, so its duration/status are the
 * final ones instead of the initial dispatch's; SQL captured on the
 * initial thread is attached then (SQL issued later on async threads
 * is captured only if those threads run under the aspect/filter).</p>
 */
public class TracingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TracingFilter.class);

    private static final Set<String> STATIC_EXTENSIONS = Set.of(
            ".js", ".mjs", ".css", ".map", ".png", ".jpg", ".jpeg", ".gif",
            ".svg", ".ico", ".webp", ".avif", ".woff", ".woff2", ".ttf",
            ".eot", ".otf", ".txt", ".xml", ".pdf");

    private final TracingService tracingService;
    private final boolean recordAllRequests;
    private final Predicate<String> flowTraceActive;

    public TracingFilter(TracingService tracingService) {
        this(tracingService, false);
    }

    public TracingFilter(TracingService tracingService, boolean recordAllRequests) {
        // Without a registry check, no flow trace id is trusted.
        this(tracingService, recordAllRequests, traceId -> false);
    }

    public TracingFilter(TracingService tracingService, boolean recordAllRequests,
                         Predicate<String> flowTraceActive) {
        this.tracingService = tracingService;
        this.recordAllRequests = recordAllRequests;
        this.flowTraceActive = flowTraceActive == null
                ? traceId -> false : flowTraceActive;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        String traceparent = request.getHeader(TraceParent.HEADER);
        String flowTraceId = request.getHeader(FlowAspect.TRACE_HEADER);
        String trimmedFlowId = flowTraceId == null ? null : flowTraceId.trim();
        boolean flowActive = trimmedFlowId != null && !trimmedFlowId.isEmpty()
                && isFlowTraceActive(trimmedFlowId);
        boolean headerTraced = TraceParent.parse(traceparent).isPresent() || flowActive;
        if (isExcludedPath(request) || (!headerTraced && !recordAllRequests)) {
            filterChain.doFilter(request, response);
            return;
        }

        TraceContext context = null;
        long startMs = System.currentTimeMillis();
        boolean captureStarted = false;
        boolean pushed = false;
        try {
            context = tracingService.startServerContext(traceparent,
                    request.getHeader(TraceParent.TRACESTATE_HEADER),
                    trimmedFlowId, flowActive);
            TraceContextHolder.push(context);
            pushed = true;
            // H3/M1: unsampled traces skip SQL capture entirely (the
            // flow aspect starts its own session when an SSE trace is
            // live, so UI steps still see their SQL).
            if (context.sampled()) {
                SqlCapture.begin();
                captureStarted = true;
            }
        } catch (Throwable t) {
            log.debug("Tracing filter setup failed: {}", t.toString());
        }

        Throwable failure = null;
        try {
            filterChain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            try {
                if (context != null) {
                    List<String> sql = captureStarted ? SqlCapture.drain() : List.of();
                    if (failure == null && request.isAsyncStarted()) {
                        deferToAsyncCompletion(request, response, context, sql, startMs);
                    } else {
                        recordCompletion(request, response, context, sql,
                                failure, startMs);
                    }
                } else if (captureStarted) {
                    SqlCapture.drain();
                }
            } catch (Throwable t) {
                log.debug("Tracing filter completion failed: {}", t.toString());
            } finally {
                // Pop only what this filter pushed: a setup failure must
                // not pop an outer (host) context off the stack.
                if (pushed) {
                    TraceContextHolder.pop();
                }
            }
        }
    }

    private boolean isFlowTraceActive(String traceId) {
        try {
            return flowTraceActive.test(traceId);
        } catch (Throwable t) {
            log.debug("Flow trace-active check failed: {}", t.toString());
            return false;
        }
    }

    private void recordCompletion(HttpServletRequest request,
                                  HttpServletResponse response,
                                  TraceContext context, List<String> sql,
                                  Throwable failure, long startMs) {
        long endMs = System.currentTimeMillis();
        tracingService.recordDbSpans(context, sql, startMs, endMs);
        Object route = request.getAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        tracingService.recordServerSpan(context, request.getMethod(),
                route == null ? null : route.toString(),
                response.getStatus(),
                failure == null ? null : failure.getClass().getSimpleName(),
                startMs, endMs);
    }

    /**
     * Async request: record on completion/error/timeout with the final
     * status. If the listener cannot be attached, record now rather
     * than lose the span (status may still change — noted limitation).
     */
    private void deferToAsyncCompletion(HttpServletRequest request,
                                        HttpServletResponse response,
                                        TraceContext context, List<String> sql,
                                        long startMs) {
        try {
            AsyncContext async = request.getAsyncContext();
            // H4: onTimeout/onError are typically followed by
            // onComplete; the server span must be recorded exactly once.
            java.util.concurrent.atomic.AtomicBoolean recorded =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            async.addListener(new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    recordQuietly(event, null);
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    recordQuietly(event, new IllegalStateException("async timeout"));
                }

                @Override
                public void onError(AsyncEvent event) {
                    recordQuietly(event, event.getThrowable());
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                    // Re-attach so a restarted async cycle still completes us.
                    try {
                        event.getAsyncContext().addListener(this);
                    } catch (Throwable t) {
                        log.debug("Tracing async listener re-attach failed: {}",
                                t.toString());
                    }
                }

                private void recordQuietly(AsyncEvent event, Throwable failure) {
                    if (!recorded.compareAndSet(false, true)) return;
                    try {
                        HttpServletRequest req = (HttpServletRequest) event
                                .getSuppliedRequest();
                        HttpServletResponse res = (HttpServletResponse) event
                                .getSuppliedResponse();
                        recordCompletion(req != null ? req : request,
                                res != null ? res : response,
                                context, sql, failure, startMs);
                    } catch (Throwable t) {
                        log.debug("Tracing async completion failed: {}", t.toString());
                    }
                }
            }, request, response);
        } catch (Throwable t) {
            log.debug("Tracing async deferral failed, recording now: {}", t.toString());
            recordCompletion(request, response, context, sql, null, startMs);
        }
    }

    /**
     * Exclusion on the decoded, normalised path (the path Spring routes
     * on): percent-escapes decoded, matrix content removed, duplicate
     * slashes collapsed, compared case-insensitively so variants can
     * only widen the exclusion, never evade it.
     */
    private boolean isExcludedPath(HttpServletRequest request) {
        String path = decodedPath(request).toLowerCase(Locale.ROOT);
        if (path.equals("/apiscope") || path.startsWith("/apiscope/")
                || path.equals("/actuator") || path.startsWith("/actuator/")
                || path.equals("/favicon.ico") || path.startsWith("/h2-console")
                || path.startsWith("/static/") || path.startsWith("/assets/")
                || path.startsWith("/webjars/")) {
            return true;
        }
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        return dot > slash && STATIC_EXTENSIONS.contains(path.substring(dot));
    }

    private String decodedPath(HttpServletRequest request) {
        String path = null;
        try {
            if (ServletRequestPathUtils.hasParsedRequestPath(request)) {
                path = ServletRequestPathUtils.getParsedRequestPath(request)
                        .pathWithinApplication().value();
            }
        } catch (RuntimeException ignored) {
            path = null;
        }
        if (path == null || path.isBlank()) {
            String uri = request.getRequestURI();
            String contextPath = request.getContextPath();
            path = uri == null ? ""
                    : contextPath != null && !contextPath.isEmpty()
                            && uri.startsWith(contextPath)
                            ? uri.substring(contextPath.length()) : uri;
            try {
                path = UriUtils.decode(path, StandardCharsets.UTF_8);
            } catch (RuntimeException ignored) {
                // Keep the raw path; exclusion checks still apply to it.
            }
        }
        java.util.Deque<String> segments = new java.util.ArrayDeque<>();
        for (String segment : path.split("/", -1)) {
            int semicolon = segment.indexOf(';');
            String clean = semicolon >= 0 ? segment.substring(0, semicolon) : segment;
            if (clean.isEmpty() || clean.equals(".")) continue;
            if (clean.equals("..")) {
                segments.pollLast();
                continue;
            }
            segments.addLast(clean);
        }
        return segments.isEmpty() ? "/" : "/" + String.join("/", segments);
    }
}
