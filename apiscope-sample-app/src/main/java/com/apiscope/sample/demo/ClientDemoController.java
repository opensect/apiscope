package com.apiscope.sample.demo;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import com.apiscope.sample.client.BillingDownstreamClient;
import com.apiscope.sample.client.BillingDownstreamClient.ClientCallContext;
import com.apiscope.sample.client.FeignBillingClient;
import com.apiscope.sample.client.RestClientBillingClient;
import com.apiscope.sample.client.RestTemplateBillingClient;
import com.apiscope.sample.client.WebClientBillingClient;
import com.apiscope.sample.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Service-to-service technique demos: each endpoint creates / fetches an
 * invoice on the downstream billing service over real HTTP using a
 * different client technique. With one instance running the downstream is
 * this same app (self-call); point {@code sample.downstream.base-url} at
 * a second instance and the identical endpoints become cross-service
 * calls — try it with APIScope tracing enabled and watch the merged trace.
 *
 * <p>Correlation id, idempotency key and Authorization headers are
 * propagated downstream, as a real service would. If the downstream is
 * down, every technique returns the same clean 502 and this app stays
 * up.</p>
 */
@RestController
@RequestMapping("/api/v1/demo/clients")
public class ClientDemoController {

    private final RestTemplateBillingClient restTemplateClient;
    private final RestClientBillingClient restClientClient;
    private final WebClientBillingClient webClientClient;
    private final FeignBillingClient feignClient;

    public ClientDemoController(RestTemplateBillingClient restTemplateClient,
                                RestClientBillingClient restClientClient,
                                WebClientBillingClient webClientClient,
                                FeignBillingClient feignClient) {
        this.restTemplateClient = restTemplateClient;
        this.restClientClient = restClientClient;
        this.webClientClient = webClientClient;
        this.feignClient = feignClient;
    }

    /** Create an invoice downstream via RestTemplate. */
    @PostMapping("/rest-template/invoices")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createViaRestTemplate(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return create(restTemplateClient, request, requestId, idempotencyKey, authorization);
    }

    /** Fetch an invoice from downstream via RestTemplate. */
    @GetMapping("/rest-template/invoices/{id}")
    public ApiResponse<InvoiceResponse> getViaRestTemplate(
            @PathVariable Long id,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return get(restTemplateClient, id, requestId, authorization);
    }

    /** Create an invoice downstream via RestClient (Spring Framework 6 fluent client). */
    @PostMapping("/rest-client/invoices")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createViaRestClient(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return create(restClientClient, request, requestId, idempotencyKey, authorization);
    }

    /** Fetch an invoice from downstream via RestClient. */
    @GetMapping("/rest-client/invoices/{id}")
    public ApiResponse<InvoiceResponse> getViaRestClient(
            @PathVariable Long id,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return get(restClientClient, id, requestId, authorization);
    }

    /** Create an invoice downstream via WebClient (reactive client, bounded block). */
    @PostMapping("/web-client/invoices")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createViaWebClient(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return create(webClientClient, request, requestId, idempotencyKey, authorization);
    }

    /** Fetch an invoice from downstream via WebClient. */
    @GetMapping("/web-client/invoices/{id}")
    public ApiResponse<InvoiceResponse> getViaWebClient(
            @PathVariable Long id,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return get(webClientClient, id, requestId, authorization);
    }

    /** Create an invoice downstream via OpenFeign (declarative client). */
    @PostMapping("/feign/invoices")
    public ResponseEntity<ApiResponse<InvoiceResponse>> createViaFeign(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return create(feignClient, request, requestId, idempotencyKey, authorization);
    }

    /** Fetch an invoice from downstream via OpenFeign. */
    @GetMapping("/feign/invoices/{id}")
    public ApiResponse<InvoiceResponse> getViaFeign(
            @PathVariable Long id,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return get(feignClient, id, requestId, authorization);
    }

    private ResponseEntity<ApiResponse<InvoiceResponse>> create(
            BillingDownstreamClient client, CreateInvoiceRequest request,
            String requestId, String idempotencyKey, String authorization) {
        String correlationId = requestId == null || requestId.isBlank()
                ? UUID.randomUUID().toString() : requestId;
        InvoiceResponse invoice = client.createInvoice(request,
                new ClientCallContext(correlationId, idempotencyKey, authorization));
        return ResponseEntity.status(201)
                .header("X-Request-Id", correlationId)
                .body(ApiResponse.ok(
                        "Invoice created downstream via " + client.technique(), invoice));
    }

    private ApiResponse<InvoiceResponse> get(BillingDownstreamClient client, Long id,
                                             String requestId, String authorization) {
        String correlationId = requestId == null || requestId.isBlank()
                ? UUID.randomUUID().toString() : requestId;
        InvoiceResponse invoice = client.getInvoice(id,
                new ClientCallContext(correlationId, null, authorization));
        return ApiResponse.ok(
                "Invoice fetched downstream via " + client.technique(), invoice);
    }
}
