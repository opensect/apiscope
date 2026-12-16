package com.apiscope.flow.tracing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Client spans carry the target's host:port split into
 * {@code server.address}/{@code server.port}, plus {@code peer.service}
 * when the authority matches a configured {@code label=url} peer — the
 * raw material the topology graph is built from. Peer URLs themselves
 * are never recorded.
 */
class ClientSpanEnrichmentTest {

    private final SpanStore store = new SpanStore(1000);
    private final TraceContext context = new TraceContext(
            TraceParent.newTraceId(), TraceParent.newSpanId(), null, true, null);

    @AfterEach
    void clear() {
        TraceContextHolder.clear();
    }

    private TracingService serviceWithPeers(List<String> peers) {
        return new TracingService(
                new TracingProperties(true, "payment", peers, null, 1.0, 1000, 2),
                store, null);
    }

    private Span onlyClientSpan() {
        return store.byTraceId(context.traceId()).stream()
                .filter(span -> span.kind().equals("client"))
                .findFirst().orElseThrow();
    }

    @Test
    void configuredPeerAuthorityGetsPeerServiceLabel() {
        TracingService service = serviceWithPeers(
                List.of("billing=http://billing.internal:8080"));

        service.recordClientSpan(context, "GET", "billing.internal:8080",
                200, null, 100, 140);

        Span span = onlyClientSpan();
        assertThat(span.attributes())
                .containsEntry("server.address", "billing.internal")
                .containsEntry("server.port", 8080)
                .containsEntry("peer.service", "billing");
        assertThat(span.operationName()).isEqualTo("GET billing");
        assertThat(span.attributes().toString()).doesNotContain("http://");
    }

    @Test
    void peerWithoutExplicitPortMatchesSchemeDefaultPort() {
        TracingService service = serviceWithPeers(
                List.of("secure=https://secure.internal"));

        service.recordClientSpan(context, "GET", "secure.internal:443",
                200, null, 100, 140);

        assertThat(onlyClientSpan().attributes())
                .containsEntry("peer.service", "secure");
    }

    @Test
    void externalTargetHasAddressAndPortButNoPeerLabel() {
        TracingService service = serviceWithPeers(
                List.of("billing=http://billing.internal:8080"));

        service.recordClientSpan(context, "POST", "api.example.com:443",
                503, null, 100, 140);

        Span span = onlyClientSpan();
        assertThat(span.attributes())
                .containsEntry("server.address", "api.example.com")
                .containsEntry("server.port", 443)
                .doesNotContainKey("peer.service");
        assertThat(span.operationName()).isEqualTo("POST api.example.com:443");
        assertThat(span.status()).isEqualTo("error");
    }

    @Test
    void bareHostTargetStillRecordsWithoutPort() {
        TracingService service = serviceWithPeers(List.of());

        service.recordClientSpan(context, "GET", "legacy-host",
                200, null, 100, 140);

        Span span = onlyClientSpan();
        assertThat(span.attributes())
                .containsEntry("server.address", "legacy-host")
                .doesNotContainKey("server.port");
        assertThat(span.operationName()).isEqualTo("GET legacy-host");
    }

    @Test
    void interceptorPassesAuthorityWithDefaultPort() throws Exception {
        TracingService service = serviceWithPeers(List.of());
        TraceContextHolder.push(context);
        TracingRestTemplateInterceptor interceptor =
                new TracingRestTemplateInterceptor(service);
        MockClientHttpRequest request = new MockClientHttpRequest(
                HttpMethod.GET, URI.create("https://api.example.com/v1/charges"));
        ClientHttpRequestExecution execution = (req, body) ->
                new MockClientHttpResponse(new byte[0], HttpStatus.OK);

        interceptor.intercept(request, new byte[0], execution);

        Span span = onlyClientSpan();
        assertThat(span.attributes())
                .containsEntry("server.address", "api.example.com")
                .containsEntry("server.port", 443);
        // The path never reaches the span.
        assertThat(span.operationName()).isEqualTo("GET api.example.com:443");
    }

    @Test
    void targetAuthorityParsing() {
        assertThat(TargetAuthority.of(URI.create("http://billing:8080/api")))
                .isEqualTo("billing:8080");
        assertThat(TargetAuthority.of(URI.create("http://billing/api")))
                .isEqualTo("billing:80");
        assertThat(TargetAuthority.of(URI.create("https://billing/api")))
                .isEqualTo("billing:443");
        assertThat(TargetAuthority.of(URI.create("/relative/path"))).isNull();
        assertThat(TargetAuthority.parse("[::1]:8080"))
                .isEqualTo(new TargetAuthority.HostPort("::1", 8080));
        assertThat(TargetAuthority.parse("billing"))
                .isEqualTo(new TargetAuthority.HostPort("billing", null));
    }
}
