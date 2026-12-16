package com.apiscope.flow.tracing;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.sql.SqlCapture;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.List;

/**
 * Creates a server span for traced inbound requests: those carrying a
 * {@code traceparent} header (trace started in another service) or the
 * Flow Tracer's trace header. When {@code recordAllRequests} is on
 * ({@code apiscope.graph.record-all-requests}, default true) ordinary
 * traffic also starts a trace — sampling still applies — so the Graph
 * topology view has live data; turn it off to keep the original
 * header-only behaviour. APIScope's own endpoints, Actuator and static
 * noise never create server spans.
 *
 * <p>The trace context is pushed for the request duration so method
 * (aspect), SQL and outbound client spans join the same trace. All
 * tracing work is failure-isolated; the host request always proceeds.</p>
 */
public class TracingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TracingFilter.class);

    private final TracingService tracingService;
    private final boolean recordAllRequests;

    public TracingFilter(TracingService tracingService) {
        this(tracingService, false);
    }

    public TracingFilter(TracingService tracingService, boolean recordAllRequests) {
        this.tracingService = tracingService;
        this.recordAllRequests = recordAllRequests;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        String traceparent = request.getHeader(TraceParent.HEADER);
        String flowTraceId = request.getHeader(FlowAspect.TRACE_HEADER);
        boolean headerTraced = traceparent != null || flowTraceId != null;
        if (isExcludedPath(request) || (!headerTraced && !recordAllRequests)) {
            filterChain.doFilter(request, response);
            return;
        }

        TraceContext context = null;
        long startMs = System.currentTimeMillis();
        boolean captureStarted = false;
        try {
            context = tracingService.startServerContext(traceparent,
                    request.getHeader(TraceParent.TRACESTATE_HEADER),
                    flowTraceId == null ? null : flowTraceId.trim());
            TraceContextHolder.push(context);
            SqlCapture.begin();
            captureStarted = true;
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
                    long endMs = System.currentTimeMillis();
                    List<String> sql = captureStarted ? SqlCapture.drain() : List.of();
                    tracingService.recordDbSpans(context, sql, startMs, endMs);
                    Object route = request.getAttribute(
                            HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                    tracingService.recordServerSpan(context, request.getMethod(),
                            route == null ? null : route.toString(),
                            response.getStatus(),
                            failure == null ? null : failure.getClass().getSimpleName(),
                            startMs, endMs);
                } else if (captureStarted) {
                    SqlCapture.drain();
                }
            } catch (Throwable t) {
                log.debug("Tracing filter completion failed: {}", t.toString());
            } finally {
                TraceContextHolder.pop();
            }
        }
    }

    private boolean isExcludedPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String path = uri == null ? ""
                : contextPath != null && uri.startsWith(contextPath)
                        ? uri.substring(contextPath.length()) : uri;
        return path.equals("/apiscope") || path.startsWith("/apiscope/")
                || path.equals("/actuator") || path.startsWith("/actuator/")
                || path.equals("/favicon.ico") || path.startsWith("/h2-console");
    }
}
