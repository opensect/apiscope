package com.apiscope.sample.common;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mapping.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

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

    /**
     * Database constraint failures (duplicate unique values, overlong
     * strings that slipped past validation) are client conflicts, not
     * 500s. The raw database message is never echoed — it can contain
     * schema details.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleDataIntegrity(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        log.warn("Data integrity violation on {}: {}",
                request.getRequestURI(), ex.getMostSpecificCause().getMessage());
        return error(HttpStatus.CONFLICT,
                "The request conflicts with existing data (for example a "
                        + "duplicate unique value). Check the values and retry.",
                request);
    }

    /** A concurrent update won the optimistic-locking race — retryable 409. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleOptimisticLocking(
            OptimisticLockingFailureException ex, HttpServletRequest request) {
        return error(HttpStatus.CONFLICT,
                "This record was changed by another request at the same time. "
                        + "Reload it and retry.",
                request);
    }

    /**
     * Unknown sort property in a Pageable (e.g. {@code ?sort=nope}) — the
     * repository throws PropertyReferenceException, which is a client
     * error (400), not a 500.
     */
    @ExceptionHandler(PropertyReferenceException.class)
    public ResponseEntity<ApiError> handleBadSortProperty(
            PropertyReferenceException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST,
                "Unknown sort property '" + ex.getPropertyName()
                        + "'. Sort by a real field of the resource.",
                request);
    }

    /** Wrong type for a path/query parameter (e.g. {@code ?page=abc}). */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST,
                "Parameter '" + ex.getName() + "' has an invalid value '"
                        + ex.getValue() + "'.",
                request);
    }

    /** A required query parameter was not sent at all. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiError> handleMissingParameter(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST,
                "Required parameter '" + ex.getParameterName() + "' is missing.",
                request);
    }

    /** A required multipart part (e.g. the attachment file) was not sent. */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiError> handleMissingPart(
            MissingServletRequestPartException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST,
                "Required file part '" + ex.getRequestPartName() + "' is missing.",
                request);
    }

    /**
     * Malformed JSON (or a JSON value of the wrong shape) in the request
     * body — same ApiError shape as every other client error instead of
     * Spring's default error body.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST,
                "Request body could not be read. Send valid JSON matching "
                        + "the endpoint's expected fields and types.",
                request);
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String message,
                                           HttpServletRequest request) {
        return ResponseEntity.status(status).body(ApiError.of(
                status.value(), status.getReasonPhrase(), message, request.getRequestURI()));
    }
}
