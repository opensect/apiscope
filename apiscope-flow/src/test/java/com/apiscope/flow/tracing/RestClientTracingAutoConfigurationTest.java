package com.apiscope.flow.tracing;

import com.apiscope.flow.autoconfigure.ApiTracingAutoConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RestClient propagation: with tracing enabled, a client built from
 * Boot's auto-configured {@code RestClient.Builder} must carry the W3C
 * {@code traceparent} header and record a client span — the same
 * guarantee RestTemplate/WebClient/Feign already had.
 */
class RestClientTracingAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ApiTracingAutoConfiguration.class,
                    RestClientAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    JacksonAutoConfiguration.class));

    @AfterEach
    void clear() {
        TraceContextHolder.clear();
    }

    @Test
    void restClientBuilderPropagatesTraceparentAndRecordsClientSpan() {
        runner.withPropertyValues("apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("tracingRestClientCustomizer");
                    TraceContext parent = new TraceContext(TraceParent.newTraceId(),
                            TraceParent.newSpanId(), null, true, null);
                    TraceContextHolder.push(parent);

                    AtomicReference<MockClientHttpRequest> captured = new AtomicReference<>();
                    RestClient client = context.getBean(RestClient.Builder.class).clone()
                            .requestFactory((uri, method) -> {
                                MockClientHttpRequest request =
                                        new MockClientHttpRequest(method, uri);
                                request.setResponse(new MockClientHttpResponse(
                                        new byte[0], HttpStatus.OK));
                                captured.set(request);
                                return request;
                            })
                            .build();
                    client.get().uri(URI.create("http://billing:8080/api/v1/billing/ping"))
                            .retrieve().toBodilessEntity();

                    String header = captured.get().getHeaders()
                            .getFirst(TraceParent.HEADER);
                    assertThat(TraceParent.parse(header)).isPresent();
                    assertThat(TraceParent.parse(header).get().traceId())
                            .isEqualTo(parent.traceId());
                    assertThat(context.getBean(SpanStore.class)
                            .byTraceId(parent.traceId()))
                            .anyMatch(span -> span.kind().equals("client")
                                    && span.parentSpanId().equals(parent.spanId()));
                });
    }

    @Test
    void noRestClientCustomizerWhenTracingDisabled() {
        runner.run(context ->
                assertThat(context).doesNotHaveBean("tracingRestClientCustomizer"));
    }
}
