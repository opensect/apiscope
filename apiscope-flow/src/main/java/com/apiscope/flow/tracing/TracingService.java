package com.apiscope.flow.tracing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

import java.net.URI;
import java.util.HashMap;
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
 * every service that shares the ratio). An inbound sampled flag is
 * honoured only when the local sampling decision for that trace id
 * also samples (H3): a remote caller sending {@code traceparent} flags
 * {@code 01} on every request cannot force 100% recording when the
 * local ratio is lower. Unsampled traces still propagate
 * {@code traceparent} with flags {@code 00} but record no spans, and
 * aspect/SQL capture is skipped for them.</p>
 *
 * <p>Continuation guard: an inbound {@code traceparent} joins an
 * existing local trace only when its parent span is known locally or
 * the trace has no local spans yet (the normal first hop into this
 * service). If the trace already has local spans but the claimed
 * parent is unknown, the caller could be injecting spans into someone
 * else's trace, so a fresh trace is started instead. Trade-off: a
 * second inbound call from an upstream service into the same trace,
 * whose parent span lives upstream, forks into a new trace rather
 * than joining — accepted, since the alternative lets any remote
 * caller pollute a victim trace by guessing/replaying its id.</p>
 */
public class TracingService {

    private static final Logger log = LoggerFactory.getLogger(TracingService.class);

    private final TracingProperties properties;
    private final SpanStore spanStore;
    private final String serviceName;
    private final String dbSystem;
    /** host:port authority -> configured peer label, for client spans. */
    private final Map<String, String> peerLabelsByAuthority;

    /**
     * Trace ids with a server span currently in flight (M10), mapped to
     * an expiry epoch-ms backstop. Registered at request start so two
     * concurrent inbound calls claiming the same unknown-parent trace
     * cannot both pass the continuation guard before either records a
     * span. Bounded; released when the server span is recorded.
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> inFlightTraces =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_IN_FLIGHT_TRACES = 10_000;
    private static final long IN_FLIGHT_TTL_MS = 300_000L;

    public TracingService(TracingProperties properties, SpanStore spanStore,
                          Environment environment) {
        this.properties = properties;
        this.spanStore = spanStore;
        this.serviceName = resolveServiceName(properties, environment);
        this.dbSystem = resolveDbSystem(environment);
        this.peerLabelsByAuthority = resolvePeerLabels(properties);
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
        return startServerContext(traceparentHeader, tracestate, flowTraceId, false);
    }

    /**
     * As {@link #startServerContext(String, String, String)}, but the
     * flow-tracer trace id is honoured only when
     * {@code flowTraceActive} says that trace is actually registered
     * and still active in the SSE registry. Any other valid-hex value
     * from a remote caller is ignored, so it cannot pollute (or join)
     * an existing trace.
     */
    public TraceContext startServerContext(String traceparentHeader, String tracestate,
                                           String flowTraceId, boolean flowTraceActive) {
        Optional<TraceParent.Parsed> parsed = TraceParent.parse(traceparentHeader);
        if (parsed.isPresent()) {
            TraceParent.Parsed parent = parsed.get();
            boolean knownParent = spanStore.hasSpan(
                    parent.traceId(), parent.parentSpanId());
            if (knownParent) {
                claimInFlight(parent.traceId());
                // H3: local sampling decision applies on top of the
                // inbound flag; remote callers cannot force recording.
                boolean sampled = parent.sampled() && isSampled(parent.traceId());
                return new TraceContext(parent.traceId(), TraceParent.newSpanId(),
                        parent.parentSpanId(), sampled, tracestate);
            }
            if (!spanStore.hasTrace(parent.traceId())
                    && claimInFlight(parent.traceId())) {
                boolean sampled = parent.sampled() && isSampled(parent.traceId());
                return new TraceContext(parent.traceId(), TraceParent.newSpanId(),
                        parent.parentSpanId(), sampled, tracestate);
            }
            // Unknown parent into an existing/in-flight local trace:
            // do not join it (continuation guard, M10 race included).
            String fresh = TraceParent.newTraceId();
            claimInFlight(fresh);
            return new TraceContext(fresh, TraceParent.newSpanId(), null,
                    isSampled(fresh), tracestate);
        }
        String traceId = flowTraceActive && TraceParent.isValidTraceId(flowTraceId)
                ? flowTraceId : TraceParent.newTraceId();
        claimInFlight(traceId);
        return new TraceContext(traceId, TraceParent.newSpanId(), null,
                isSampled(traceId), tracestate);
    }

    /**
     * Atomically register a trace id as in flight. Returns false when
     * the trace is already in flight (or the registry is full), which
     * the continuation guard treats as "do not join".
     */
    private boolean claimInFlight(String traceId) {
        if (traceId == null) return false;
        long now = System.currentTimeMillis();
        Long existing = inFlightTraces.get(traceId);
        if (existing != null && existing > now) return false;
        if (existing != null) inFlightTraces.remove(traceId, existing);
        if (inFlightTraces.size() >= MAX_IN_FLIGHT_TRACES) {
            inFlightTraces.entrySet().removeIf(e -> e.getValue() <= now);
            if (inFlightTraces.size() >= MAX_IN_FLIGHT_TRACES) return false;
        }
        return inFlightTraces.putIfAbsent(traceId, now + IN_FLIGHT_TTL_MS) == null;
    }

    private void releaseInFlight(String traceId) {
        if (traceId != null) inFlightTraces.remove(traceId);
    }

    /** Deterministic sampling decision for a locally started trace. */
    public boolean isSampled(String traceId) {
        double ratio = properties.samplingRatio();
        if (ratio >= 1.0) return true;
        if (ratio <= 0.0) return false;
        long hash = Long.parseUnsignedLong(traceId.substring(0, 16), 16);
        // Unsigned remainder: the signed % is negative for half of all
        // trace ids, which sampled ~50 points too many.
        return Long.remainderUnsigned(hash, 10_000) / 10_000.0 < ratio;
    }

    public void recordServerSpan(TraceContext context, String method, String route,
                                 int statusCode, String errorType,
                                 long startMs, long endMs) {
        // Server span ends the in-flight registration either way.
        if (context != null) releaseInFlight(context.traceId());
        if (context == null || !context.sampled()) return;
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

    /**
     * Records an outbound HTTP call. {@code target} is the host:port
     * authority (see {@link TargetAuthority}); it is split into the
     * OpenTelemetry {@code server.address} / {@code server.port}
     * attributes, and when it matches a configured {@code label=url}
     * peer the span also carries {@code peer.service=<label>} so the
     * topology graph can name the target service. Peer URLs themselves
     * are never recorded. A bare host (no port) still works and simply
     * gets no port or peer label.
     */
    public void recordClientSpan(TraceContext context, String method, String target,
                                 int statusCode, String errorType,
                                 long startMs, long endMs) {
        if (context == null || !context.sampled()) return;
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (method != null) attributes.put("http.request.method", method);
        String peerLabel = null;
        try {
            TargetAuthority.HostPort hostPort = TargetAuthority.parse(target);
            if (hostPort.host() != null) {
                attributes.put("server.address", hostPort.host());
            }
            if (hostPort.port() != null) {
                attributes.put("server.port", hostPort.port());
                peerLabel = peerLabelsByAuthority.get(
                        TargetAuthority.normalize(target.trim()));
                if (peerLabel != null) attributes.put("peer.service", peerLabel);
            }
        } catch (Throwable t) {
            // Enrichment is best-effort; the span itself still records.
            log.debug("Client span target enrichment failed: {}", t.toString());
        }
        if (statusCode > 0) attributes.put("http.response.status_code", statusCode);
        if (errorType != null) attributes.put("error.type", errorType);
        String displayTarget = peerLabel != null ? peerLabel : target;
        String operation = (method == null ? "HTTP" : method)
                + (displayTarget == null || displayTarget.isBlank()
                        ? "" : " " + displayTarget);
        record(context, operation, "client",
                statusCode >= 500 || errorType != null ? "error" : "ok",
                attributes, startMs, endMs);
    }

    public void recordInternalSpan(TraceContext context, String operationName,
                                   String errorType, long startMs, long endMs) {
        if (context == null || !context.sampled()) return;
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (errorType != null) attributes.put("error.type", errorType);
        record(context, operationName, "internal",
                errorType != null ? "error" : "ok", attributes, startMs, endMs);
    }

    /** One db span per captured SQL statement, literals sanitized away. */
    public void recordDbSpans(TraceContext context, List<String> sqlStatements,
                              long startMs, long endMs) {
        // M1: unsampled traces pay no sanitize/record cost at all.
        if (context == null || !context.sampled() || sqlStatements == null) {
            return;
        }
        int recorded = 0;
        for (String sql : sqlStatements) {
            if (++recorded > 100) break;
            if (sql == null || sql.startsWith("[further SQL")) continue;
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

    /**
     * Maps each configured peer's host:port authority to its label, so a
     * client span to that authority can be attributed to the named
     * service. Only the label is ever exposed; peer URLs stay private.
     */
    private Map<String, String> resolvePeerLabels(TracingProperties properties) {
        Map<String, String> labels = new HashMap<>();
        try {
            for (PeerCollector.Peer peer : PeerCollector.parsePeers(properties.peers())) {
                String authority = TargetAuthority.of(URI.create(peer.baseUrl()));
                if (authority != null) {
                    labels.putIfAbsent(TargetAuthority.normalize(authority),
                            peer.label());
                }
            }
        } catch (Throwable t) {
            log.debug("Peer label resolution failed: {}", t.toString());
            return Map.of();
        }
        return Map.copyOf(labels);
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
