package com.apiscope.sample.billing;

/** Lifecycle of a billing invoice. */
public enum InvoiceStatus {
    ISSUED,
    PAID,
    PARTIALLY_REFUNDED,
    REFUNDED
}
