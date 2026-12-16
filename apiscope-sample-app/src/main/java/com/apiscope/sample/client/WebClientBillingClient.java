package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
    public InvoiceResponse createInvoice(CreateInvoiceRequest request,
                                         ClientCallContext context) {
        try {
            InvoiceResponse body = webClient.post()
                    .uri("/api/v1/billing/invoices")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .bodyValue(request)
                    .retrieve()
                    .bodyToMono(InvoiceResponse.class)
                    .block(readTimeout);
            return requireBody(body);
        } catch (WebClientResponseException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (WebClientRequestException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (IllegalStateException ex) {
            // Mono.block(timeout) expiry surfaces as IllegalStateException.
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service timed out", ex);
        }
    }

    @Override
    public InvoiceResponse getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            InvoiceResponse body = webClient.get()
                    .uri("/api/v1/billing/invoices/{id}", invoiceId)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> applyContext(headers, context))
                    .retrieve()
                    .bodyToMono(InvoiceResponse.class)
                    .block(readTimeout);
            return requireBody(body);
        } catch (WebClientResponseException ex) {
            throw DownstreamErrors.fromStatus(technique(),
                    ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (WebClientRequestException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (IllegalStateException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service timed out", ex);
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
