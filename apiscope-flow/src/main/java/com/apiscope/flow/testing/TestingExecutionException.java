package com.apiscope.flow.testing;

/**
 * The test itself could not run (target unreachable or timed out), as
 * opposed to the target answering with an error status. Mapped to HTTP 502
 * with a plain-English message and a {@code kind} of {@code "connection"}
 * or {@code "timeout"}.
 */
class TestingExecutionException extends RuntimeException {

    private final String kind;

    TestingExecutionException(String kind, String message) {
        super(message);
        this.kind = kind;
    }

    String kind() {
        return kind;
    }
}
