package com.apiscope.flow.tracing;

import feign.RequestInterceptor;
import feign.RequestTemplate;

/**
 * Propagates {@code traceparent} on outbound Feign calls made during a
 * traced request. Registered only when Feign is on the classpath
 * (optional dependency), where Spring Cloud OpenFeign picks up
 * {@link RequestInterceptor} beans automatically. Feign's interceptor API
 * has no response hook, so no client span is recorded here — the remote
 * server span still joins the trace via the propagated header.
 */
public class TracingFeignInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        try {
            applyTraced(template);
        } catch (Throwable t) {
            // Tracing must never break the host Feign call.
            org.slf4j.LoggerFactory.getLogger(TracingFeignInterceptor.class)
                    .debug("Feign tracing failed: {}", t.toString());
        }
    }

    private void applyTraced(RequestTemplate template) {
        TraceContext parent = TraceContextHolder.current();
        if (parent == null) return;
        TraceContext client = parent.child(TraceParent.newSpanId());
        // Feign's header() appends: remove any existing values first so
        // exactly one traceparent is sent — unless it is the host app's
        // own tracing header, which is left untouched.
        String existing = firstHeader(template, TraceParent.HEADER);
        if (existing != null && !TraceParent.isOurs(existing, parent.traceId())) {
            return;
        }
        removeHeader(template, TraceParent.HEADER);
        template.header(TraceParent.HEADER, client.traceparent());
        if (client.tracestate() != null
                && firstHeader(template, TraceParent.TRACESTATE_HEADER) == null) {
            template.header(TraceParent.TRACESTATE_HEADER, client.tracestate());
        }
    }

    private static String firstHeader(RequestTemplate template, String name) {
        for (var entry : template.headers().entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return entry.getValue().iterator().next();
            }
        }
        return null;
    }

    private static void removeHeader(RequestTemplate template, String name) {
        // headers() is a copy; removeHeader is the mutating API.
        for (String key : java.util.List.copyOf(template.headers().keySet())) {
            if (key.equalsIgnoreCase(name)) {
                template.removeHeader(key);
            }
        }
    }
}
