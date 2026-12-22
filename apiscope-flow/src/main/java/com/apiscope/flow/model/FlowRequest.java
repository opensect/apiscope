package com.apiscope.flow.model;

import java.util.Map;

/**
 * Describes a single API request to execute and trace.
 * Sent by the frontend as the body of {@code POST /apiscope/api/flow/execute}.
 *
 * @param httpMethod           HTTP method (GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS).
 * @param path                 URL path, may contain {@code {param}} tokens.
 * @param pathParams           Values to substitute into {@code {param}} tokens (may be null/empty).
 * @param queryParams          Query string key-value pairs appended to the URL (may be null/empty).
 * @param body                 JSON request body (POST / PUT / PATCH / DELETE); may be null.
 * @param authorizationHeader  Optional Bearer token forwarded as {@code Authorization} header.
 */
public record FlowRequest(
        String              httpMethod,
        String              path,
        Map<String, String> pathParams,
        Map<String, String> queryParams,
        String              body,
        String              authorizationHeader
) {
    /**
     * Never render the authorization header, body, or parameter values:
     * a stray {@code log.debug("{}", request)} must not leak secrets.
     * Only the method, path template and parameter names are shown.
     */
    @Override
    public String toString() {
        return "FlowRequest[httpMethod=" + httpMethod
                + ", path=" + path
                + ", pathParams=" + (pathParams == null ? null : pathParams.keySet())
                + ", queryParams=" + (queryParams == null ? null : queryParams.keySet())
                + ", body=" + (body == null ? null : "***")
                + ", authorizationHeader="
                + (authorizationHeader == null ? null : "***") + "]";
    }
}
