package com.apiscope.core.testing;

/**
 * Body of {@code POST /apiscope/api/testing/mock-data}. Only the endpoint
 * identity is accepted — the backend resolves authoritative metadata from
 * the scanner, so a client cannot steer the prompt with invented fields.
 */
public record MockDataRequest(String httpMethod, String path) {}
