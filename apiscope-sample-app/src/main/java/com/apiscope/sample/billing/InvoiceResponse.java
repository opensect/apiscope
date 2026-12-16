package com.apiscope.sample.billing;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Invoice as exchanged over HTTP — entities never leave the service layer. */
public record InvoiceResponse(
        Long id,
        String invoiceNumber,
        String customerName,
        String customerEmail,
        BigDecimal amount,
        String currency,
        String description,
        InvoiceStatus status,
        BigDecimal refundedAmount,
        Instant issuedAt,
        LocalDate dueDate,
        String attachmentName) {
}
