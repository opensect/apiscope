package com.apiscope.sample.client;

import com.apiscope.sample.billing.CreateInvoiceRequest;
import com.apiscope.sample.billing.InvoiceResponse;
import com.apiscope.sample.common.DownstreamClientException;
import com.apiscope.sample.common.DownstreamUnavailableException;

/**
 * One downstream billing client per HTTP technique (RestTemplate,
 * RestClient, WebClient, OpenFeign). All four implement this contract and
 * share the same failure semantics, so the demo endpoints behave
 * identically whichever technique is used:
 *
 * <ul>
 *   <li>downstream 4xx → {@link DownstreamClientException} (status passed through)</li>
 *   <li>downstream unreachable / timeout / 5xx →
 *       {@link DownstreamUnavailableException} (clean 502, app stays up)</li>
 * </ul>
 *
 * <p>Trace-context propagation is <em>not</em> coded here: when APIScope
 * tracing is enabled its auto-registered interceptors add the W3C
 * {@code traceparent} header to every one of these clients. Without
 * APIScope the calls are plain HTTP — the sample app has no APIScope
 * imports at all.</p>
 */
public interface BillingDownstreamClient {

    /** Technique name shown in demo responses and error messages. */
    String technique();

    DownstreamResult createInvoice(CreateInvoiceRequest request, ClientCallContext context);

    DownstreamResult getInvoice(Long invoiceId, ClientCallContext context);

    /**
     * What the downstream actually answered: body plus its status and
     * Location / X-Request-Id headers, so the demo endpoint can propagate
     * them instead of always claiming 201 (an idempotent replay downstream
     * is a 200, and the caller should see that).
     */
    record DownstreamResult(InvoiceResponse invoice, int status,
                            String location, String requestId) {
    }

    /**
     * Headers a real service propagates on downstream calls: a correlation
     * id, the caller's idempotency key for safe create retries, and the
     * caller's Authorization header (so a secured downstream sees the
     * original caller). Any field may be null.
     */
    record ClientCallContext(String requestId, String idempotencyKey, String authorization) {

        public static ClientCallContext empty() {
            return new ClientCallContext(null, null, null);
        }
    }
}
