package com.apiscope.sample.common;

import org.springframework.http.HttpStatus;

/**
 * The downstream answered with a 4xx (for example invoice not found, or a
 * validation error). The status is passed through to our caller instead of
 * being masked as a 502 — a client error downstream is still a client
 * error here.
 */
public class DownstreamClientException extends RuntimeException {

    private final HttpStatus status;

    public DownstreamClientException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
