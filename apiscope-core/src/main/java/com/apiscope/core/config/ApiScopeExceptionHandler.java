package com.apiscope.core.config;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Exception handler scoped to APIScope's own controllers.
 * Converts errors into clean JSON responses of the shape
 * {@code {"error": "...", "kind": "..."}} (the UI reads {@code error};
 * {@code kind} is additive).
 *
 * <p>Client errors keep their real HTTP status (400 for malformed JSON or a
 * missing parameter, 405 for a wrong method, 415 for a wrong media type, …)
 * instead of being flattened to 500. Internal exception messages are never
 * leaked to the client; the full stack trace is logged server-side.</p>
 */
@RestControllerAdvice(basePackages = "com.apiscope")
public class ApiScopeExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeExceptionHandler.class);

    /** Handles @Validated failures on @RequestBody (e.g. blank question in ChatRequest). */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidationErrors(MethodArgumentNotValidException ex) {
        List<String> messages = new ArrayList<>();
        ex.getBindingResult().getFieldErrors().forEach(fe ->
                messages.add(fe.getField() + ": " + fe.getDefaultMessage()));
        // Object-level (global) errors have no field — include them too, or a
        // purely global failure would produce an empty message.
        ex.getBindingResult().getGlobalErrors().forEach(ge ->
                messages.add(String.valueOf(ge.getDefaultMessage())));
        String message = messages.isEmpty() ? "Validation failed" : String.join("; ", messages);
        log.debug("[APIScope] Validation failed: {}", message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", message, "kind", "validation"));
    }

    /** Handles @Validated failures on method parameters (query/path/header). */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Map<String, String>> handleConstraintViolations(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .collect(Collectors.joining("; "));
        if (message.isBlank()) message = "Validation failed";
        log.debug("[APIScope] Validation failed: {}", message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", message, "kind", "validation"));
    }

    /**
     * Handles everything else. Spring MVC client errors implement
     * {@link ErrorResponse} and keep their status; anything unexpected is a
     * 500 with a generic message (details go to the server log only).
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleGenericErrors(Exception ex) {
        if (ex instanceof ErrorResponse errorResponse) {
            HttpStatusCode status = errorResponse.getStatusCode();
            if (status.is5xxServerError()) {
                log.error("[APIScope] Request failed with {}: {}", status, ex.getMessage(), ex);
                return ResponseEntity.status(status)
                        .headers(errorResponse.getHeaders())
                        .body(Map.of("error",
                                "An unexpected error occurred. Please try again later.",
                                "kind", "server-error"));
            }
            log.warn("[APIScope] Client error {}: {}", status, ex.getMessage());
            HttpStatus httpStatus = HttpStatus.resolve(status.value());
            // Preserve Spring's plain-English detail for client errors
            // (for example which parameter is missing); it never contains
            // internal state. Headers such as Allow (405) and
            // WWW-Authenticate (401) are copied through.
            String detail = errorResponse.getBody() == null
                    ? null : errorResponse.getBody().getDetail();
            String message = detail != null && !detail.isBlank() ? detail
                    : httpStatus != null ? httpStatus.getReasonPhrase()
                            : "Request failed";
            return ResponseEntity.status(status)
                    .headers(errorResponse.getHeaders())
                    .body(Map.of("error", message, "kind", "client-error"));
        }
        log.error("[APIScope] Unexpected error handling request.", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error",
                        "An unexpected error occurred. Please try again later.",
                        "kind", "server-error"));
    }
}
