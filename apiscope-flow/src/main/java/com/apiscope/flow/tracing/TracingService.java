package com.apiscope.flow.tracing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Records spans into the bounded {@link SpanStore}. Every method is
 * failure-isolated: tracing must never break the host app, so internal
 * errors are logged at debug and swallowed.
 *
 * <p>Sampling is deterministic per trace ID (same trace, same decision in
 * every service that shares the ratio); an inbound sampled flag is always
 * respected. Unsampled traces still propagate {@code traceparent} with
 * flags {@code 00} but record no spans.</p>
 */
public class TracingService {

    private static final Logger log = LoggerFactory.getLogger(TracingService.class);

    private final TracingProperties properties;
    private final SpanStore spanStore;
    private final String serviceName;
    private final String dbSystem;

    public TracingService(TracingProperties properties, SpanStore spanStore,
                          Environment environment) {
        this.properties = properties;
        this.spanStore = spanStore;
        this.serviceName = resolveServiceName(properties, environment);
        this.dbSystem = resolveDbSystem(environment);
    }

    public String serviceName() {
        return serviceName;
    }

    public SpanStore spanStore() {
        return spanStore;
    }

    /**
     * Starts/continues a trace for an inbound request. A valid
     * {@code traceparent} continues that trace; an invalid one starts a
     * new trace (never an error). A flow-tracer trace ID (32 hex) is
     * honoured as the trace ID so SSE and distributed views line up.
     */
    public TraceContext startServerContext(String traceparentHeader, String tracestate,
                                           String flowTraceId) {
        Optional<TraceParent.Parsed> parsed = TraceParent.parse(traceparentHeader);
        if (parsed.isPresent()) {
            TraceParent.Parsed parent = parsed.get();
            return new TraceContext(parent.traceId(), TraceParent.newSpanId(),
                    parent.parentSpanId(), parent.sampled(), tracestate);
        }
        String traceId = TraceParent.isValidTraceId(flowTraceId)
                ? flowTraceId : TraceParent.newTraceId();
        return new TraceContext(traceId, TraceParent.newSpanId(), null,
                isSampled(traceId), tracestate);
    }

    /** Deterministic sampling decision for a locally started trace. */
    public boolean isSampled(String traceId) {
        double ratio = properties.samplingRatio();
        if (ratio >= 1.0) return true;
        if (ratio <= 0.0) return false;
        long hash = Long.parseUnsignedLong(traceId.substring(0, 16), 16);
        return (hash % 10_000) / 10_000.0 < ratio;
    }

    public void recordServerSpan(TraceContext context, String method, String route,
                                 int statusCode, String errorType,
                                 long startMs, long endMs) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (method != null) attributes.put("http.request.method", method);
        if (route != null) attributes.put("http.route", route);
        if (statusCode > 0) attributes.put("http.response.status_code", statusCode);
        if (errorType != null) attributes.put("error.type", errorType);
        String operation = (method == null ? "HTTP" : method)
                + (route == null ? "" : " " + route);
        record(context, operation, "server",
                statusCode >= 500 || errorType != null ? "error" : "ok",
                attributes, startMs, endMs);
    }

    public void recordClientSpan(TraceContext context, String method, String target,
                                 int statusCode, String errorType,
                                 long startMs, long endMs) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (method != null) attributes.put("http.request.method", method);
        if (target != null) attributes.put("server.address", target);
        if (statusCode > 0) attributes.put("http.response.status_code", statusCode);
        if (errorType != null) attributes.put("error.type", errorType);
        record(context, (method == null ? "HTTP" : method) + " " + target, "client",
                statusCode >= 500 || errorType != null ? "error" : "ok",
                attributes, startMs, endMs);
    }

    public void recordInternalSpan(TraceContext context, String operationName,
                                   String errorType, long startMs, long endMs) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (errorType != null) attributes.put("error.type", errorType);
        record(context, operationName, "internal",
                errorType != null ? "error" : "ok", attributes, startMs, endMs);
    }

    /** One db span per captured SQL statement, literals sanitized away. */
    public void recordDbSpans(TraceContext context, List<String> sqlStatements,
                              long startMs, long endMs) {
        if (sqlStatements == null) return;
        for (String sql : sqlStatements) {
            Map<String, Object> attributes = new LinkedHashMap<>();
            attributes.put("db.system", dbSystem);
            attributes.put("db.statement", SqlSanitizer.sanitize(sql));
            record(context.child(TraceParent.newSpanId()),
                    SqlSanitizer.operationName(sql), "db", "ok",
                    attributes, startMs, endMs);
        }
    }

    private void record(TraceContext context, String operationName, String kind,
                        String status, Map<String, Object> attributes,
                        long startMs, long endMs) {
        try {
            if (context == null || !context.sampled()) return;
            spanStore.add(new Span(context.traceId(), context.spanId(),
                    context.parentSpanId(), serviceName, operationName, kind,
                    startMs, endMs, endMs - startMs, status, attributes));
        } catch (Throwable t) {
            log.debug("Tracing span recording failed: {}", t.toString());
        }
    }

    private String resolveServiceName(TracingProperties properties, Environment environment) {
        if (properties.serviceName() != null && !properties.serviceName().isBlank()) {
            return properties.serviceName().trim();
        }
        String appName = environment == null
                ? null : environment.getProperty("spring.application.name");
        return appName == null || appName.isBlank() ? "unknown-service" : appName.trim();
    }

    private String resolveDbSystem(Environment environment) {
        String url = environment == null
                ? null : environment.getProperty("spring.datasource.url");
        if (url == null) return "unknown";
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("postgresql")) return "postgresql";
        if (lower.contains("mysql")) return "mysql";
        if (lower.contains("mariadb")) return "mariadb";
        if (lower.contains("h2")) return "h2";
        if (lower.contains("oracle")) return "oracle";
        if (lower.contains("sqlserver")) return "mssql";
        if (lower.contains("mongodb")) return "mongodb";
        return "unknown";
    }
}
