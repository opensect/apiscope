package com.apiscope.flow.tracing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Propagates {@code traceparent} on outbound RestTemplate and RestClient
 * calls made during a traced request and records a client span (its
 * duration vs the remote server span is the service-to-service latency).
 * Calls outside a traced request pass through untouched.
 *
 * <p>Failure isolation (M2): header mutation and span recording are
 * guarded so a tracing failure can never break, replace, or mask the
 * host call — the host request executes exactly once and its response
 * or original exception is preserved.</p>
 */
public class TracingRestTemplateInterceptor implements ClientHttpRequestInterceptor {

    private static final Logger log =
            LoggerFactory.getLogger(TracingRestTemplateInterceptor.class);

    private final TracingService tracingService;

    public TracingRestTemplateInterceptor(TracingService tracingService) {
        this.tracingService = tracingService;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                        ClientHttpRequestExecution execution)
            throws IOException {
        TraceContext parent = null;
        TraceContext client = null;
        try {
            parent = TraceContextHolder.current();
            if (parent != null) {
                client = parent.child(TraceParent.newSpanId());
                // Never overwrite the host app's own tracing headers:
                // set ours only when absent or already ours.
                String existing = request.getHeaders().getFirst(TraceParent.HEADER);
                if (existing == null || TraceParent.isOurs(existing, parent.traceId())) {
                    request.getHeaders().set(TraceParent.HEADER, client.traceparent());
                    if (client.tracestate() != null
                            && request.getHeaders()
                                    .getFirst(TraceParent.TRACESTATE_HEADER) == null) {
                        request.getHeaders().set(TraceParent.TRACESTATE_HEADER,
                                client.tracestate());
                    }
                }
            }
        } catch (Throwable t) {
            log.debug("Client tracing setup failed: {}", t.toString());
            client = null; // host call still proceeds, untraced
        }
        if (parent == null || client == null) {
            return execution.execute(request, body);
        }
        long startMs = System.currentTimeMillis();
        try {
            ClientHttpResponse response = execution.execute(request, body);
            recordQuietly(client, request, statusOf(response), null, startMs);
            return response;
        } catch (IOException | RuntimeException ex) {
            recordQuietly(client, request, 0,
                    ex.getClass().getSimpleName(), startMs);
            throw ex;
        }
    }

    private int statusOf(ClientHttpResponse response) {
        try {
            return response == null ? 0 : response.getStatusCode().value();
        } catch (Throwable t) {
            log.debug("Client span status read failed: {}", t.toString());
            return 0;
        }
    }

    private void recordQuietly(TraceContext client, HttpRequest request,
                               int status, String errorType, long startMs) {
        try {
            tracingService.recordClientSpan(client,
                    request.getMethod() == null ? null : request.getMethod().name(),
                    TargetAuthority.of(request.getURI()), status, errorType,
                    startMs, System.currentTimeMillis());
        } catch (Throwable t) {
            log.debug("Client span recording failed: {}", t.toString());
        }
    }
}
