package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import feign.FeignException;
import feign.RetryableException;

/**
 * OpenFeign demo client: delegates to the declarative {@link BillingFeignApi}
 * and translates Feign's exceptions into the shared failure semantics —
 * {@link RetryableException} (connection refused / timeout) and downstream
 * 5xx become a clean 502, downstream 4xx passes through. This wrapper is
 * the fallback layer a real service puts around a Feign client (often
 * alongside Resilience4j circuit breaking).
 */
public class FeignBillingClient implements BillingDownstreamClient {

    private final BillingFeignApi api;

    public FeignBillingClient(BillingFeignApi api) {
        this.api = api;
    }

    @Override
    public String technique() {
        return "OpenFeign";
    }

    @Override
    public DownstreamResult createInvoice(CreateInvoiceRequest request,
                                          ClientCallContext context) {
        try {
            return result(api.createInvoice(request,
                    context == null ? null : context.requestId(),
                    context == null ? null : context.idempotencyKey(),
                    context == null ? null : context.authorization()));
        } catch (RetryableException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (FeignException ex) {
            throw DownstreamErrors.fromStatus(technique(), ex.status(),
                    ex.contentUTF8(), ex);
        }
    }

    @Override
    public DownstreamResult getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            return result(api.getInvoice(invoiceId,
                    context == null ? null : context.requestId(),
                    context == null ? null : context.authorization()));
        } catch (RetryableException ex) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service unreachable", ex);
        } catch (FeignException ex) {
            throw DownstreamErrors.fromStatus(technique(), ex.status(),
                    ex.contentUTF8(), ex);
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
}
