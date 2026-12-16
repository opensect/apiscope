package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Service-to-service calls with {@link RestClient} — Spring Framework 6's
 * fluent synchronous client, the modern replacement for RestTemplate.
 * Built from Boot's auto-configured {@code RestClient.Builder}, so
 * timeouts (configured in {@code DownstreamClientConfig}) and any
 * auto-registered interceptors apply.
 */
public class RestClientBillingClient implements BillingDownstreamClient {

    private final RestClient restClient;

    public RestClientBillingClient(RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public String technique() {
        return "RestClient";
    }

    @Override
    public InvoiceResponse createInvoice(CreateInvoiceRequest request,
                                         ClientCallContext context) {
        try {
            InvoiceResponse body = restClient.post()
                    .uri("/api/v1/billing/invoices")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .body(request)
                    .retrieve()
                    .body(InvoiceResponse.class);
            return requireBody(body);
        } catch (HttpStatusCodeException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (ResourceAccessException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (RestClientException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing call failed", ex);
        }
    }

    @Override
    public InvoiceResponse getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            InvoiceResponse body = restClient.get()
                    .uri("/api/v1/billing/invoices/{id}", invoiceId)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .retrieve()
                    .body(InvoiceResponse.class);
            return requireBody(body);
        } catch (HttpStatusCodeException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (ResourceAccessException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (RestClientException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing call failed", ex);
        }
    }

    private InvoiceResponse requireBody(InvoiceResponse body) {
        if (body == null) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an empty body", null);
        }
        return body;
    }

    private void applyContext(HttpHeaders headers, ClientCallContext context) {
        if (context == null) {
            return;
        }
        if (context.requestId() != null) {
            headers.set("X-Request-Id", context.requestId());
        }
        if (context.idempotencyKey() != null) {
            headers.set("Idempotency-Key", context.idempotencyKey());
        }
        if (context.authorization() != null) {
            headers.set(HttpHeaders.AUTHORIZATION, context.authorization());
        }
    }
}
