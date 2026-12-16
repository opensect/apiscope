package com.apiscope.flow.testing;

/**
 * Port for executing one API-testing request against the host app itself.
 * Implementations must reuse the SSRF-safe URL building and header
 * allowlists — this must never become an open proxy.
 */
public interface TestingExecutor {

    /**
     * Runs the request synchronously.
     *
     * @throws IllegalArgumentException   invalid method/path/params/headers (HTTP 400)
     * @throws TestingExecutionException  target unreachable or timed out (HTTP 502)
     */
    TestingExecuteResponse execute(TestingExecuteRequest request);
}
