package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Service-to-service calls with {@link RestTemplate} — the classic
 * synchronous client still found in most Spring codebases. The template
 * is built from Boot's {@code RestTemplateBuilder} (see
 * {@code DownstreamClientConfig}), so connect/read timeouts and any
 * auto-registered interceptors apply.
 */
public class RestTemplateBillingClient implements BillingDownstreamClient {

    private final RestTemplate restTemplate;
    private final String baseUrl;

    public RestTemplateBillingClient(RestTemplate restTemplate, String baseUrl) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl;
    }

    @Override
    public String technique() {
        return "RestTemplate";
    }

    @Override
    public DownstreamResult createInvoice(CreateInvoiceRequest request,
                                          ClientCallContext context) {
        try {
            ResponseEntity<InvoiceResponse> response = restTemplate.exchange(
                    baseUrl + "/api/v1/billing/invoices", HttpMethod.POST,
                    new HttpEntity<>(request, headers(context, true)), InvoiceResponse.class);
            return result(response);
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
    public DownstreamResult getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            ResponseEntity<InvoiceResponse> response = restTemplate.exchange(
                    baseUrl + "/api/v1/billing/invoices/{id}", HttpMethod.GET,
                    new HttpEntity<>(headers(context, false)), InvoiceResponse.class, invoiceId);
            return result(response);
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

    private DownstreamResult result(ResponseEntity<InvoiceResponse> response) {
        if (response.getBody() == null) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an empty body", null);
        }
        java.net.URI location = response.getHeaders().getLocation();
        return new DownstreamResult(response.getBody(),
                response.getStatusCode().value(),
                location == null ? null : location.toString(),
                response.getHeaders().getFirst("X-Request-Id"));
    }

    static HttpHeaders headers(ClientCallContext context, boolean jsonBody) {
        HttpHeaders headers = new HttpHeaders();
        if (jsonBody) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        headers.setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
        if (context != null) {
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
        return headers;
    }
}
