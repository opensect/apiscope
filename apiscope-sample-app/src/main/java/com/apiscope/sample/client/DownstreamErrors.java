package com.apiscope.sample.client;

import com.apiscope.sample.common.DownstreamClientException;
import com.apiscope.sample.common.DownstreamUnavailableException;
import org.springframework.http.HttpStatus;

/**
 * Shared translation of downstream failures into the two exception types
 * the global handler understands. Keeping this in one place is what makes
 * all four client techniques fail gracefully in exactly the same way.
 */
final class DownstreamErrors {

    private DownstreamErrors() {
    }

    /** Downstream answered: 4xx passes through, anything else is unavailable. */
    static RuntimeException fromStatus(String technique, int statusCode, String detail,
                                       Throwable cause) {
        if (statusCode >= 400 && statusCode < 500) {
            HttpStatus status = HttpStatus.resolve(statusCode);
            return new DownstreamClientException(
                    status == null ? HttpStatus.BAD_REQUEST : status,
                    "Downstream billing service rejected the request ("
                            + statusCode + ") via " + technique
                            + (detail == null || detail.isBlank() ? "" : ": " + detail));
        }
        return unavailable(technique,
                "Downstream billing service returned " + statusCode, cause);
    }

    /** Downstream never answered (refused, DNS, timeout) or the call broke. */
    static DownstreamUnavailableException unavailable(String technique, String detail,
                                                      Throwable cause) {
        return new DownstreamUnavailableException(technique,
                detail + " via " + technique, cause);
    }
}
