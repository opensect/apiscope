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
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        durationMs = Math.max(0, endEpochMs - startEpochMs);
    }
}
