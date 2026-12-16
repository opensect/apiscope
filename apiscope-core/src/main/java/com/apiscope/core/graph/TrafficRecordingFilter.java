package com.apiscope.core.graph;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;

/**
 * Times each request and records it in the {@link TrafficRecorder}
 * under its matched path pattern
 * ({@link HandlerMapping#BEST_MATCHING_PATTERN_ATTRIBUTE}), so
 * {@code /api/users/42} counts towards {@code /api/users/{id}}.
 *
 * <p>Requests without a matched pattern (static resources, 404s) and
 * APIScope's own {@code /apiscope/**} plus {@code /actuator/**} paths
 * are not recorded — the graph must not count itself. Recording
 * failures are swallowed; the host request always proceeds exactly as
 * it would without this filter.</p>
 */
public class TrafficRecordingFilter extends OncePerRequestFilter {

    private final TrafficRecorder recorder;

    public TrafficRecordingFilter(TrafficRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {
        long startNanos = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            recordQuietly(request, response, startNanos);
        }
    }

    private void recordQuietly(HttpServletRequest request,
                               HttpServletResponse response, long startNanos) {
        try {
            Object pattern = request.getAttribute(
                    HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (!(pattern instanceof String pathPattern) || pathPattern.isBlank()) {
                return;
            }
            if (isExcluded(pathPattern) || isExcluded(request.getRequestURI())) {
                return;
            }
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            recorder.record(request.getMethod(), pathPattern,
                    response.getStatus(), durationMs, System.currentTimeMillis());
        } catch (Throwable ignored) {
            // Never let traffic recording affect the host response.
        }
    }

    private static boolean isExcluded(String path) {
        return path != null && (path.startsWith("/apiscope/")
                || path.equals("/apiscope")
                || path.startsWith("/actuator/")
                || path.equals("/actuator"));
    }
}
