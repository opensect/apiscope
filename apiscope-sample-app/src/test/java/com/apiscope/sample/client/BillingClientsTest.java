package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import com.apiscope.sample.billing.InvoiceStatus;
import com.apiscope.sample.client.BillingDownstreamClient.ClientCallContext;
import com.apiscope.sample.common.DownstreamClientException;
import com.apiscope.sample.common.DownstreamUnavailableException;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Unit tests for the four downstream client techniques: happy path,
 * header propagation, downstream 4xx pass-through and graceful
 * unavailable (502) mapping — no live server needed
 * (MockRestServiceServer / stub exchange function / fake Feign API).
 */
class BillingClientsTest {

    private static final String BASE = "http://billing.test";
    private static final String INVOICE_JSON = """
            {"id":7,"invoiceNumber":"INV-TEST007","customerName":"Alice Johnson",
             "customerEmail":"alice@example.com","amount":149.99,"currency":"USD",
             "description":"demo","status":"ISSUED","refundedAmount":0,
             "issuedAt":"2026-12-16T10:00:00Z","dueDate":"2027-01-15",
             "attachmentName":null}""";
    private static final CreateInvoiceRequest CREATE = new CreateInvoiceRequest(
            "Alice Johnson", "alice@example.com", new BigDecimal("149.99"),
            "USD", "demo", null);
    private static final ClientCallContext CONTEXT =
            new ClientCallContext("req-123", "idem-456", "Basic dXNlcg==");

    // ── RestTemplate ─────────────────────────────────────────────────────

    @Test
    void restTemplateCreatesInvoiceAndPropagatesHeaders() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo(BASE + "/api/v1/billing/invoices"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Request-Id", "req-123"))
                .andExpect(header("Idempotency-Key", "idem-456"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Basic dXNlcg=="))
                .andRespond(withSuccess(INVOICE_JSON, MediaType.APPLICATION_JSON));

        var result = new RestTemplateBillingClient(restTemplate, BASE)
                .createInvoice(CREATE, CONTEXT);

        assertThat(result.invoice().invoiceNumber()).isEqualTo("INV-TEST007");
        assertThat(result.status()).isEqualTo(200);
        server.verify();
    }

    @Test
    void restTemplateMapsDownstream5xxToUnavailable() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo(BASE + "/api/v1/billing/invoices/7"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> new RestTemplateBillingClient(restTemplate, BASE)
                .getInvoice(7L, ClientCallContext.empty()))
                .isInstanceOf(DownstreamUnavailableException.class);
    }

    // ── RestClient ───────────────────────────────────────────────────────

    @Test
    void restClientGetsInvoice() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(BASE + "/api/v1/billing/invoices/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(INVOICE_JSON, MediaType.APPLICATION_JSON));

        var result = new RestClientBillingClient(builder.build())
                .getInvoice(7L, ClientCallContext.empty());

        assertThat(result.invoice().id()).isEqualTo(7L);
        server.verify();
    }

    @Test
    void restClientPassesThroughDownstream404() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(BASE + "/api/v1/billing/invoices/99"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> new RestClientBillingClient(builder.build())
                .getInvoice(99L, ClientCallContext.empty()))
                .isInstanceOfSatisfying(DownstreamClientException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    // ── WebClient ────────────────────────────────────────────────────────

    @Test
    void webClientCreatesInvoiceAndPropagatesHeaders() {
        AtomicReference<org.springframework.web.reactive.function.client.ClientRequest>
                captured = new AtomicReference<>();
        WebClient webClient = WebClient.builder().baseUrl(BASE)
                .exchangeFunction(request -> {
                    captured.set(request);
                    return Mono.just(ClientResponse.create(HttpStatus.CREATED)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(INVOICE_JSON)
                            .build());
                })
                .build();

        var result = new WebClientBillingClient(webClient, Duration.ofSeconds(5))
                .createInvoice(CREATE, CONTEXT);

        assertThat(result.invoice().status()).isEqualTo(InvoiceStatus.ISSUED);
        // Downstream 201 propagates instead of being flattened.
        assertThat(result.status()).isEqualTo(201);
        assertThat(captured.get().headers().getFirst("X-Request-Id")).isEqualTo("req-123");
        assertThat(captured.get().headers().getFirst(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Basic dXNlcg==");
    }

    @Test
    void webClientMapsConnectionFailureToUnavailable() {
        WebClient webClient = WebClient.builder().baseUrl(BASE)
                .exchangeFunction(request -> Mono.error(new WebClientRequestException(
                        new java.net.ConnectException("refused"), HttpMethod.GET,
                        URI.create(BASE + "/api/v1/billing/invoices/7"), new HttpHeaders())))
                .build();

        assertThatThrownBy(() -> new WebClientBillingClient(webClient, Duration.ofSeconds(5))
                .getInvoice(7L, ClientCallContext.empty()))
                .isInstanceOf(DownstreamUnavailableException.class);
    }

    // ── OpenFeign ────────────────────────────────────────────────────────

    @Test
    void feignCreatesInvoice() {
        BillingFeignApi api = new BillingFeignApi() {
            @Override
            public org.springframework.http.ResponseEntity<InvoiceResponse> createInvoice(
                    CreateInvoiceRequest request, String requestId,
                    String idempotencyKey, String authorization) {
                assertThat(requestId).isEqualTo("req-123");
                assertThat(idempotencyKey).isEqualTo("idem-456");
                return org.springframework.http.ResponseEntity
                        .status(HttpStatus.CREATED)
                        .header("Location", BASE + "/api/v1/billing/invoices/7")
                        .header("X-Request-Id", "req-123")
                        .body(sampleInvoice());
            }

            @Override
            public org.springframework.http.ResponseEntity<InvoiceResponse> getInvoice(
                    Long invoiceId, String requestId, String authorization) {
                return org.springframework.http.ResponseEntity.ok(sampleInvoice());
            }
        };

        var result = new FeignBillingClient(api).createInvoice(CREATE, CONTEXT);

        assertThat(result.invoice().invoiceNumber()).isEqualTo("INV-TEST007");
        assertThat(result.status()).isEqualTo(201);
        assertThat(result.location()).isEqualTo(BASE + "/api/v1/billing/invoices/7");
        assertThat(result.requestId()).isEqualTo("req-123");
    }

    @Test
    void feignMapsRetryableToUnavailableAnd404ToClientError() {
        Request feignRequest = Request.create(Request.HttpMethod.GET,
                BASE + "/api/v1/billing/invoices/7", Map.of(), null, StandardCharsets.UTF_8);
        BillingFeignApi down = new BillingFeignApi() {
            @Override
            public org.springframework.http.ResponseEntity<InvoiceResponse> createInvoice(
                    CreateInvoiceRequest r, String a, String b, String c) {
                throw new RetryableException(-1, "Connection refused",
                        Request.HttpMethod.POST, (Long) null, feignRequest);
            }

            @Override
            public org.springframework.http.ResponseEntity<InvoiceResponse> getInvoice(
                    Long id, String a, String b) {
                throw new FeignException.NotFound("not found", feignRequest,
                        new byte[0], Map.of());
            }
        };
        FeignBillingClient client = new FeignBillingClient(down);

        assertThatThrownBy(() -> client.createInvoice(CREATE, CONTEXT))
                .isInstanceOf(DownstreamUnavailableException.class);
        assertThatThrownBy(() -> client.getInvoice(7L, CONTEXT))
                .isInstanceOfSatisfying(DownstreamClientException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void webClientMapsUndecodableBodyToUnavailable() {
        WebClient webClient = WebClient.builder().baseUrl(BASE)
                .exchangeFunction(request -> Mono.just(
                        ClientResponse.create(HttpStatus.OK)
                                .header(HttpHeaders.CONTENT_TYPE,
                                        MediaType.APPLICATION_JSON_VALUE)
                                .body("this is not json")
                                .build()))
                .build();

        assertThatThrownBy(() -> new WebClientBillingClient(
                webClient, Duration.ofSeconds(5))
                .getInvoice(7L, ClientCallContext.empty()))
                .isInstanceOf(DownstreamUnavailableException.class);
    }

    @Test
    void downstreamErrorDetailIsCappedBeforeEchoing() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(BASE + "/api/v1/billing/invoices/7"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("x".repeat(5000))
                        .contentType(MediaType.TEXT_PLAIN));

        assertThatThrownBy(() -> new RestClientBillingClient(builder.build())
                .getInvoice(7L, ClientCallContext.empty()))
                .isInstanceOfSatisfying(DownstreamClientException.class,
                        ex -> assertThat(ex.getMessage().length()).isLessThan(700));
    }

    private InvoiceResponse sampleInvoice() {
        return new InvoiceResponse(7L, "INV-TEST007", "Alice Johnson",
                "alice@example.com", new BigDecimal("149.99"), "USD", "demo",
                InvoiceStatus.ISSUED, BigDecimal.ZERO,
                Instant.parse("2026-12-16T10:00:00Z"), null, null);
    }
}
