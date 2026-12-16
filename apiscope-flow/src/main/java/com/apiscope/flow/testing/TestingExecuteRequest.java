package com.apiscope.flow.testing;

import java.util.Map;

/**
 * Body of {@code POST /apiscope/api/testing/execute}: one real request to
 * run against the host app itself. {@code body} is the raw request body
 * string (or null). Headers are filtered through an allowlist before
 * anything is sent — see {@link TestingHeaderPolicy}.
 */
public record TestingExecuteRequest(
        String httpMethod,
        String path,
        Map<String, String> pathParams,
        Map<String, String> queryParams,
        Map<String, String> headers,
        String body
) {}
