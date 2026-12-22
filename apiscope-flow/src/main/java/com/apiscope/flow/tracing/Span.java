package com.apiscope.flow.tracing;

import java.util.Map;

/**
 * One span, in the exact JSON shape the UI consumes. Attribute keys follow
 * OpenTelemetry semantic conventions ({@code http.request.method},
 * {@code http.route}, {@code http.response.status_code},
 * {@code db.system}, {@code db.statement}, {@code error.type}).
 * Attributes never contain auth headers, secrets, or SQL literals.
 *
 * @param kind   {@code server|client|db|internal}
 * @param status {@code ok|error}
 */
public record Span(String traceId,
                   String spanId,
                   String parentSpanId,
                   String serviceName,
                   String operationName,
                   String kind,
                   long startEpochMs,
                   long endEpochMs,
                   long durationMs,
                   String status,
                   Map<String, Object> attributes) {

    public Span {
        // Null keys/values are dropped (Map.copyOf would throw, and a
        // peer sending {"x":null} must not break span handling).
        if (attributes == null || attributes.isEmpty()) {
            attributes = Map.of();
        } else {
            java.util.Map<String, Object> cleaned = new java.util.LinkedHashMap<>();
            attributes.forEach((key, value) -> {
                if (key != null && value != null) cleaned.put(key, value);
            });
            attributes = Map.copyOf(cleaned);
        }
        durationMs = Math.max(0, endEpochMs - startEpochMs);
    }
}
