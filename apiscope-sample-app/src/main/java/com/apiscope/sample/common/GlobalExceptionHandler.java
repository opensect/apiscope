package com.apiscope.sample.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Global error handling for the sample app's own controllers — one
 * consistent {@link ApiError} body instead of every controller inventing
 * its own. Scoped to {@code com.apiscope.sample} so it never interferes
 * with APIScope's own endpoints (or any other library's) when the starter
 * is present; with the starter removed it behaves identically, because it
 * is plain Spring MVC.
 */
@RestControllerAdvice(basePackages = "com.apiscope.sample")
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex,
                                                     HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error ->
                fieldErrors.putIfAbsent(error.getField(),
                        error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage()));
        return ResponseEntity.badRequest().body(ApiError.validation(
                "Validation failed for " + fieldErrors.size() + " field(s)",
                request.getRequestURI(), fieldErrors));
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ResourceNotFoundException ex,
                                                   HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, ex.getMessage(), request);
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConflictException ex,
                                                   HttpServletRequest request) {
        return error(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleBadRequest(IllegalArgumentException ex,
                                                     HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, ex.getMessage(), request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handleUploadTooLarge(MaxUploadSizeExceededException ex,
                                                         HttpServletRequest request) {
        return error(HttpStatus.PAYLOAD_TOO_LARGE,
                "Uploaded file exceeds the configured size limit", request);
    }

    /**
     * Downstream 4xx passes through with its original status; downstream
     * unreachable / timed out / 5xx becomes a clean 502. Either way this
     * service answers promptly and stays up.
     */
    @ExceptionHandler(DownstreamClientException.class)
    public ResponseEntity<ApiError> handleDownstreamClient(DownstreamClientException ex,
                                                           HttpServletRequest request) {
        return error(ex.status(), ex.getMessage(), request);
    }

    @ExceptionHandler(DownstreamUnavailableException.class)
    public ResponseEntity<ApiError> handleDownstreamUnavailable(
            DownstreamUnavailableException ex, HttpServletRequest request) {
        log.warn("Downstream call via {} failed: {}", ex.technique(), ex.getMessage());
        return error(HttpStatus.BAD_GATEWAY,
                "Downstream billing service is unavailable (via " + ex.technique()
                        + "). Check sample.downstream.base-url and that the downstream "
                        + "instance is running.",
                request);
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String message,
                                           HttpServletRequest request) {
        return ResponseEntity.status(status).body(ApiError.of(
                status.value(), status.getReasonPhrase(), message, request.getRequestURI()));
    }
}
