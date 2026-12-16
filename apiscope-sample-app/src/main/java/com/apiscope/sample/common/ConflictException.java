package com.apiscope.sample.common;

/**
 * The request is valid but conflicts with current state (for example a
 * refund larger than the refundable balance) — mapped to 409.
 */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
