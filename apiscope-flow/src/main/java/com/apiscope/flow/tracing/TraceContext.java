package com.apiscope.flow.tracing;

/**
 * In-flight trace context for the current request/call stack.
 * {@code spanId} is the current span; {@code parentSpanId} its parent
 * (null for a root). {@code tracestate} is passed through untouched.
 */
public record TraceContext(String traceId, String spanId, String parentSpanId,
                           boolean sampled, String tracestate) {

    public TraceContext {
        // M9: only a W3C-valid, length-capped tracestate is ever stored
        // or propagated; anything else is dropped.
        tracestate = TraceParent.validateTracestate(tracestate);
    }

    /** Header value to propagate this context to a downstream service. */
    public String traceparent() {
        return TraceParent.format(traceId, spanId, sampled);
    }

    /** Child context for a new span under the current one. */
    public TraceContext child(String childSpanId) {
        return new TraceContext(traceId, childSpanId, spanId, sampled, tracestate);
    }
}
