package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * Declarative downstream client with OpenFeign: the interface <em>is</em>
 * the client — Spring Cloud generates the HTTP implementation. The URL
 * comes from configuration ({@code sample.downstream.base-url}, normalised
 * and validated at startup — see {@code DownstreamProperties}); in a
 * service-discovery setup the {@code name} would resolve via the registry
 * instead of a fixed URL. Methods return {@link ResponseEntity} so the
 * downstream status (201 create vs 200 idempotent replay) and Location
 * header reach the caller instead of being flattened to a body.
 */
@FeignClient(name = "billing-service",
        url = "${sample.downstream.base-url:http://localhost:8080}")
public interface BillingFeignApi {

    @PostMapping(value = "/api/v1/billing/invoices",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<InvoiceResponse> createInvoice(
            @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "Authorization", required = false) String authorization);

    @GetMapping(value = "/api/v1/billing/invoices/{id}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<InvoiceResponse> getInvoice(
            @PathVariable("id") Long invoiceId,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization);
}
