package com.apiscope.sample.billing;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Application event published after an invoice is created. Listeners react
 * asynchronously (receipt generation / customer notification) so the
 * create call itself stays fast — the in-process version of the
 * event-driven pattern, no broker required.
 */
public record InvoiceCreatedEvent(
        Long invoiceId,
        String invoiceNumber,
        String customerEmail,
        BigDecimal amount,
        String currency,
        Instant occurredAt) {
}
