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
    public InvoiceResponse createInvoice(CreateInvoiceRequest request,
                                         ClientCallContext context) {
        try {
            return requireBody(api.createInvoice(request,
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
    public InvoiceResponse getInvoice(Long invoiceId, ClientCallContext context) {
        try {
            return requireBody(api.getInvoice(invoiceId,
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

    private InvoiceResponse requireBody(InvoiceResponse body) {
        if (body == null) {
            throw DownstreamErrors.unavailable(technique(),
                    "Downstream billing service returned an empty body", null);
        }
        return body;
    }
}
