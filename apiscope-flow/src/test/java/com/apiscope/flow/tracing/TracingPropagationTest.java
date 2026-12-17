package com.apiscope.flow.tracing;

import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TracingPropagationTest {

    private final SpanStore store = new SpanStore(1000);
    private final TracingService service = new TracingService(
            new TracingProperties(true, "payment", List.of(), null, 1.0, 1000, 2),
            store, null);
    private final TraceContext context = new TraceContext(
            TraceParent.newTraceId(), TraceParent.newSpanId(), null, true, "vendor=value");

    @AfterEach
    void clear() {
        TraceContextHolder.clear();
    }

    @Test
    void restTemplateInterceptorInjectsAndRecordsClientSpan() throws Exception {
        TraceContextHolder.push(context);
        TracingRestTemplateInterceptor interceptor =
                new TracingRestTemplateInterceptor(service);
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://billing:8080/api"));
        ClientHttpRequestExecution execution = (req, body) ->
                new MockClientHttpResponse(new byte[0], HttpStatus.OK);

        interceptor.intercept(request, new byte[0], execution);

        String header = request.getHeaders().getFirst(TraceParent.HEADER);
        assertThat(TraceParent.parse(header)).isPresent();
        assertThat(TraceParent.parse(header).get().traceId()).isEqualTo(context.traceId());
        assertThat(request.getHeaders().getFirst(TraceParent.TRACESTATE_HEADER))
                .isEqualTo("vendor=value");
        assertThat(store.byTraceId(context.traceId()))
                .anyMatch(span -> span.kind().equals("client")
                        && span.parentSpanId().equals(context.spanId()));
    }

    @Test
    void webClientFilterInjectsTraceparent() {
        TraceContextHolder.push(context);
        TracingWebClientFilter filter = new TracingWebClientFilter(service);
        AtomicReference<ClientRequest> captured = new AtomicReference<>();

        filter.filter(ClientRequest.create(HttpMethod.GET,
                        URI.create("http://user:8080/api")).build(),
                request -> {
                    captured.set(request);
                    return Mono.just(ClientResponse.create(HttpStatus.OK).build());
                }).block();

        String header = captured.get().headers().getFirst(TraceParent.HEADER);
        assertThat(TraceParent.parse(header)).isPresent();
        assertThat(TraceParent.parse(header).get().traceId()).isEqualTo(context.traceId());
    }

    @Test
    void feignInterceptorInjectsTraceparent() {
        TraceContextHolder.push(context);
        RequestTemplate template = new RequestTemplate();

        new TracingFeignInterceptor().apply(template);

        assertThat(template.headers()).containsKey(TraceParent.HEADER);
        String header = template.headers().get(TraceParent.HEADER).iterator().next();
        assertThat(TraceParent.parse(header).get().traceId()).isEqualTo(context.traceId());
    }

    @Test
    void hostTraceparentNeverOverwritten() throws Exception {
        TraceContextHolder.push(context);
        String hostHeader = TraceParent.format(
                TraceParent.newTraceId(), TraceParent.newSpanId(), true);
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://billing:8080/api"));
        request.getHeaders().set(TraceParent.HEADER, hostHeader);
        request.getHeaders().set(TraceParent.TRACESTATE_HEADER, "host=1");

        new TracingRestTemplateInterceptor(service).intercept(request,
                new byte[0],
                (req, body) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK));

        assertThat(request.getHeaders().get(TraceParent.HEADER))
                .containsExactly(hostHeader);
        assertThat(request.getHeaders().getFirst(TraceParent.TRACESTATE_HEADER))
                .isEqualTo("host=1");
    }

    @Test
    void feignReplacesOursAndKeepsHostHeader() {
        TraceContextHolder.push(context);
        RequestTemplate ours = new RequestTemplate();
        ours.header(TraceParent.HEADER, context.traceparent());
        new TracingFeignInterceptor().apply(ours);
        assertThat(ours.headers().get(TraceParent.HEADER)).hasSize(1);
        String replaced = ours.headers().get(TraceParent.HEADER).iterator().next();
        assertThat(TraceParent.parse(replaced).get().traceId())
                .isEqualTo(context.traceId());
        assertThat(replaced).isNotEqualTo(context.traceparent());

        String hostHeader = TraceParent.format(
                TraceParent.newTraceId(), TraceParent.newSpanId(), true);
        RequestTemplate host = new RequestTemplate();
        host.header(TraceParent.HEADER, hostHeader);
        new TracingFeignInterceptor().apply(host);
        assertThat(host.headers().get(TraceParent.HEADER))
                .containsExactly(hostHeader);
    }

    @Test
    void noContextNoInjection() throws Exception {
        TracingRestTemplateInterceptor interceptor =
                new TracingRestTemplateInterceptor(service);
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://billing:8080/api"));

        interceptor.intercept(request, new byte[0],
                (req, body) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK));

        assertThat(request.getHeaders().getFirst(TraceParent.HEADER)).isNull();
        assertThat(store.size()).isZero();
    }
}
