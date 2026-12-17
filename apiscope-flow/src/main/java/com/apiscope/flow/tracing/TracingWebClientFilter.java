package com.apiscope.flow.tracing;

import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

/**
 * Propagates {@code traceparent} on outbound WebClient calls made during
 * a traced request and records a client span. Registered only when
 * WebClient is on the classpath (optional dependency); calls outside a
 * traced request pass through untouched. Note the context is thread-local:
 * calls that hop threads inside reactive chains may lose it — the header
 * is captured eagerly at filter time, which covers the common case.
 */
public class TracingWebClientFilter implements ExchangeFilterFunction {

    private final TracingService tracingService;

    public TracingWebClientFilter(TracingService tracingService) {
        this.tracingService = tracingService;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        TraceContext parent = TraceContextHolder.current();
        if (parent == null) return next.exchange(request);
        TraceContext client = parent.child(TraceParent.newSpanId());
        // Never overwrite the host app's own tracing headers.
        String existing = request.headers().getFirst(TraceParent.HEADER);
        boolean oursToSet = existing == null
                || TraceParent.isOurs(existing, parent.traceId());
        ClientRequest traced = oursToSet
                ? ClientRequest.from(request)
                        .headers(headers -> {
                            headers.set(TraceParent.HEADER, client.traceparent());
                            if (client.tracestate() != null
                                    && headers.getFirst(TraceParent.TRACESTATE_HEADER) == null) {
                                headers.set(TraceParent.TRACESTATE_HEADER,
                                        client.tracestate());
                            }
                        })
                        .build()
                : request;
        long startMs = System.currentTimeMillis();
        String method = request.method().name();
        String target = TargetAuthority.of(request.url());
        return next.exchange(traced)
                .doOnSuccess(response -> tracingService.recordClientSpan(
                        client, method, target, response.statusCode().value(), null,
                        startMs, System.currentTimeMillis()))
                .doOnError(ex -> tracingService.recordClientSpan(
                        client, method, target, 0, ex.getClass().getSimpleName(),
                        startMs, System.currentTimeMillis()));
    }
}
