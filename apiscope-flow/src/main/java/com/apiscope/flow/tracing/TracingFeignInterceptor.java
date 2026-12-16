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
        TraceContext parent = TraceContextHolder.current();
        if (parent == null) return;
        TraceContext client = parent.child(TraceParent.newSpanId());
        template.header(TraceParent.HEADER, client.traceparent());
        if (client.tracestate() != null) {
            template.header(TraceParent.TRACESTATE_HEADER, client.tracestate());
        }
    }
}
