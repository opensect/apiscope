package com.apiscope.sample.billing;

import java.math.BigDecimal;
import java.time.Instant;

/** Refund as exchanged over HTTP. */
public record RefundResponse(
        Long id,
        Long invoiceId,
        String invoiceNumber,
        BigDecimal amount,
        String reason,
        String status,
        Instant createdAt) {
}
