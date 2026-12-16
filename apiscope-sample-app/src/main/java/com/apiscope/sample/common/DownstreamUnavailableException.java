package com.apiscope.sample.common;

/**
 * The downstream service could not be reached or failed (connection
 * refused, timeout, downstream 5xx). Mapped to a clean 502 by the global
 * handler — the circuit-breaker-style fallback every demo client shares:
 * the caller gets a clear error, this service stays up.
 */
public class DownstreamUnavailableException extends RuntimeException {

    private final String technique;

    public DownstreamUnavailableException(String technique, String message, Throwable cause) {
        super(message, cause);
        this.technique = technique;
    }

    public String technique() {
        return technique;
    }
}
