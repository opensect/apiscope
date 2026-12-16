package com.apiscope.sample.common;

import java.time.Instant;

/**
 * Generic success envelope used by the client-demo endpoints — the shape
 * many real APIs standardise on so clients always parse the same fields.
 * The billing (downstream) endpoints deliberately return plain DTOs /
 * {@code Page<T>} instead, so both styles exist side by side.
 */
public record ApiResponse<T>(boolean success, String message, T data, Instant timestamp) {

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(true, message, data, Instant.now());
    }
}
