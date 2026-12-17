package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.core.codec.DecodingException;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;

/**
 * Service-to-service calls with {@link WebClient} — the reactive,
 * non-blocking client. This servlet app uses it in blocking mode
 * ({@code .block(timeout)}) at the edge of an MVC controller, a common
 * real-world pattern when one downstream client is shared between MVC
 * and reactive code. The block is bounded by the configured read
 * timeout, so a hung downstream still fails fast into a clean 502.
 */
public class WebClientBillingClient implements BillingDownstreamClient {

    private final WebClient webClient;
    private final Duration readTimeout;

    public WebClientBillingClient(WebClient webClient, Duration readTimeout) {
        this.webClient = webClient;
        this.readTimeout = readTimeout;
    }

    @Override
    public String technique() {
        return "WebClient";
    }

    @Override
    public DownstreamResult createInvoice(CreateInvoiceRequest request,
                                          ClientCallContext context) {
        try {
            org.springframework.http.ResponseEntity<InvoiceResponse> response =
                    webClient.post()
                    .uri("/api/v1/billing/invoices")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .bodyValue(request)
                    .retrieve()
                    .toEntity(InvoiceResponse.class)
                    .block(readTimeout);
            return result(response);
        } catch (WebClientResponseException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (WebClientRequestException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (DecodingException ex) {
            // Downstream answered 2xx with a body we cannot decode (wrong
            // shape / not JSON): that is a downstream failure (502), not
            // our 500.
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an unreadable response", ex);
        } catch (IllegalStateException ex) {
            // Mono.block(timeout) expiry surfaces as IllegalStateException.
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service timed out", ex);
        }
    }

    @Override
    public DownstreamResult getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            org.springframework.http.ResponseEntity<InvoiceResponse> response =
                    webClient.get()
                    .uri("/api/v1/billing/invoices/{id}", invoiceId)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .retrieve()
                    .toEntity(InvoiceResponse.class)
                    .block(readTimeout);
            return result(response);
        } catch (WebClientResponseException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (WebClientRequestException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (DecodingException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an unreadable response", ex);
        } catch (IllegalStateException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service timed out", ex);
        }
    }

    private DownstreamResult result(
            org.springframework.http.ResponseEntity<InvoiceResponse> response) {
        if (response == null || response.getBody() == null) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an empty body", null);
        }
        java.net.URI location = response.getHeaders().getLocation();
        return new DownstreamResult(response.getBody(),
                response.getStatusCode().value(),
                location == null ? null : location.toString(),
                response.getHeaders().getFirst("X-Request-Id"));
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
