package com.apiscope.flow.tracing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Propagates {@code traceparent} on outbound WebClient calls made during
 * a traced request and records a client span. Registered only when
 * WebClient is on the classpath (optional dependency); calls outside a
 * traced request pass through untouched. Note the context is thread-local:
 * calls that hop threads inside reactive chains may lose it — the header
 * is captured eagerly at filter time, which covers the common case.
 *
 * <p>Span timing is per subscription (M2): the span id and start time
 * are created inside {@link Mono#defer}, so a retry (resubscription)
 * gets a fresh span with its own timing instead of reusing the first
 * attempt's, assembly time is not counted as call time, and
 * cancellation is recorded as an error span. Recording is
 * failure-isolated and happens at most once per subscription.</p>
 */
public class TracingWebClientFilter implements ExchangeFilterFunction {

    private static final Logger log =
            LoggerFactory.getLogger(TracingWebClientFilter.class);

    private final TracingService tracingService;

    public TracingWebClientFilter(TracingService tracingService) {
        this.tracingService = tracingService;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        TraceContext parent = TraceContextHolder.current();
        if (parent == null) return next.exchange(request);
        String method = request.method().name();
        String target = TargetAuthority.of(request.url());
        // Never overwrite the host app's own tracing headers.
        String existing = request.headers().getFirst(TraceParent.HEADER);
        boolean oursToSet = existing == null
                || TraceParent.isOurs(existing, parent.traceId());
        return Mono.defer(() -> {
            TraceContext client = parent.child(TraceParent.newSpanId());
            ClientRequest traced = oursToSet
                    ? ClientRequest.from(request)
                            .headers(headers -> {
                                headers.set(TraceParent.HEADER, client.traceparent());
                                if (client.tracestate() != null
                                        && headers.getFirst(
                                                TraceParent.TRACESTATE_HEADER) == null) {
                                    headers.set(TraceParent.TRACESTATE_HEADER,
                                            client.tracestate());
                                }
                            })
                            .build()
                    : request;
            long startMs = System.currentTimeMillis();
            AtomicBoolean recorded = new AtomicBoolean(false);
            return next.exchange(traced)
                    .doOnSuccess(response -> recordOnce(recorded, client, method,
                            target,
                            response == null ? 0 : response.statusCode().value(),
                            null, startMs))
                    .doOnError(ex -> recordOnce(recorded, client, method, target,
                            0, ex.getClass().getSimpleName(), startMs))
                    .doOnCancel(() -> recordOnce(recorded, client, method, target,
                            0, "cancelled", startMs));
        });
    }

    private void recordOnce(AtomicBoolean recorded, TraceContext client,
                            String method, String target, int status,
                            String errorType, long startMs) {
        if (!recorded.compareAndSet(false, true)) return;
        try {
            tracingService.recordClientSpan(client, method, target, status,
                    errorType, startMs, System.currentTimeMillis());
        } catch (Throwable t) {
            log.debug("WebClient span recording failed: {}", t.toString());
        }
    }
}
