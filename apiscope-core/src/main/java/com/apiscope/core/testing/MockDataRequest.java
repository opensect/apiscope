package com.apiscope.core.testing;

/**
 * Body of {@code POST /apiscope/api/testing/mock-data}. Only the endpoint
 * identity is accepted — the backend resolves authoritative metadata from
 * the scanner, so a client cannot steer generation with invented fields.
 * {@code serviceName} is optional: in a multi-service index it selects
 * which service's endpoint to use when several services expose the same
 * method+path; when absent the local service is preferred.
 */
public record MockDataRequest(String httpMethod, String path, String serviceName) {

    /** Compatibility constructor predating multi-service lookup. */
    public MockDataRequest(String httpMethod, String path) {
        this(httpMethod, path, null);
    }
}
