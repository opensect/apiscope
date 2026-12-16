package com.apiscope.sample.common;

import java.time.Instant;
import java.util.Map;

/**
 * Consistent error body for the billing / demo endpoints, produced by
 * {@link GlobalExceptionHandler}. One shape for validation failures,
 * not-found, conflicts and downstream outages — clients never have to
 * guess which fields an error carries.
 */
public record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        Map<String, String> fieldErrors) {

    public static ApiError of(int status, String error, String message, String path) {
        return new ApiError(Instant.now(), status, error, message, path, Map.of());
    }

    public static ApiError validation(String message, String path,
                                      Map<String, String> fieldErrors) {
        return new ApiError(Instant.now(), 400, "Bad Request", message, path, fieldErrors);
    }
}
