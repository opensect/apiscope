package com.apiscope.sample.common;

/** A requested resource does not exist — mapped to 404 by the global handler. */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
