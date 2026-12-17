package com.apiscope.flow.tracing;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Propagates {@code traceparent} on outbound RestTemplate and RestClient
 * calls made
 * during a traced request and records a client span (its duration vs the
 * remote server span is the service-to-service latency). Calls outside a
 * traced request pass through untouched.
 */
public class TracingRestTemplateInterceptor implements ClientHttpRequestInterceptor {

    private final TracingService tracingService;

    public TracingRestTemplateInterceptor(TracingService tracingService) {
        this.tracingService = tracingService;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                        ClientHttpRequestExecution execution)
            throws IOException {
        TraceContext parent = TraceContextHolder.current();
        if (parent == null) return execution.execute(request, body);
        TraceContext client = parent.child(TraceParent.newSpanId());
        // Never overwrite the host app's own tracing headers: set ours
        // only when absent or already ours (same trace id).
        String existing = request.getHeaders().getFirst(TraceParent.HEADER);
        if (existing == null || TraceParent.isOurs(existing, parent.traceId())) {
            request.getHeaders().set(TraceParent.HEADER, client.traceparent());
            if (client.tracestate() != null
                    && request.getHeaders().getFirst(TraceParent.TRACESTATE_HEADER) == null) {
                request.getHeaders().set(TraceParent.TRACESTATE_HEADER,
                        client.tracestate());
            }
        }
        long startMs = System.currentTimeMillis();
        try {
            ClientHttpResponse response = execution.execute(request, body);
            tracingService.recordClientSpan(client, request.getMethod().name(),
                    TargetAuthority.of(request.getURI()), response.getStatusCode().value(),
                    null, startMs, System.currentTimeMillis());
            return response;
        } catch (IOException | RuntimeException ex) {
            tracingService.recordClientSpan(client, request.getMethod().name(),
                    TargetAuthority.of(request.getURI()), 0, ex.getClass().getSimpleName(),
                    startMs, System.currentTimeMillis());
            throw ex;
        }
    }
}
