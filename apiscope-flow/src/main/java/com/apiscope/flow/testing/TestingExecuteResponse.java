package com.apiscope.flow.testing;

import java.util.Map;

/**
 * Result of a testing execution. A target 4xx/5xx is still a successful
 * execution — {@code status} carries the target's own code. {@code headers}
 * is a safe subset of the response headers (never {@code Set-Cookie});
 * {@code body} is capped and {@code truncated} says whether it was cut.
 */
public record TestingExecuteResponse(
        int status,
        long durationMs,
        Map<String, String> headers,
        String body,
        boolean truncated
) {}
