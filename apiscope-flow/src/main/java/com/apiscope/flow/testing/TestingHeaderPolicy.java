package com.apiscope.flow.testing;

import org.springframework.http.HttpHeaders;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Header allowlists for API Testing execution. Request headers are
 * forwarded only when explicitly safe ({@code Authorization},
 * {@code Content-Type}, {@code Accept}, conditional headers and custom
 * {@code X-*}); everything else — {@code Host}, {@code Content-Length},
 * hop-by-hop headers, {@code Cookie}, {@code X-Forwarded-*}, the APIScope
 * admin token and the flow trace header — is stripped so the execute
 * endpoint can never be used to smuggle them into the host app. Response
 * headers are reduced to a safe subset; {@code Set-Cookie} never returns.
 */
final class TestingHeaderPolicy {

    private static final Set<String> ALLOWED_REQUEST_HEADERS = Set.of(
            "authorization", "content-type", "accept", "accept-language",
            "if-match", "if-none-match", "if-modified-since", "if-unmodified-since");

    private static final Set<String> BLOCKED_REQUEST_HEADERS = Set.of(
            "host", "content-length", "connection", "cookie", "transfer-encoding",
            "te", "trailer", "upgrade", "keep-alive", "proxy-authorization",
            "proxy-connection", "x-real-ip", "x-apiscope-admin-token",
            "x-flow-trace-id");

    private static final Set<String> ALLOWED_RESPONSE_HEADERS = Set.of(
            "content-type", "location", "cache-control", "etag", "expires",
            "last-modified", "retry-after", "www-authenticate", "x-request-id",
            "x-correlation-id");

    private TestingHeaderPolicy() {}

    /**
     * Filters user-supplied request headers.
     *
     * @throws IllegalArgumentException on a malformed header name or a value
     *                                  containing CR/LF (header injection)
     */
    static Map<String, String> filterRequestHeaders(Map<String, String> headers) {
        Map<String, String> filtered = new LinkedHashMap<>();
        if (headers == null) return filtered;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null || !name.matches("[A-Za-z0-9-]+")) {
                throw new IllegalArgumentException("Invalid header name: " + name);
            }
            if (value == null) continue;
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                throw new IllegalArgumentException(
                        "Header value must not contain line breaks: " + name);
            }
            String lower = name.toLowerCase(Locale.ROOT);
            boolean allowed = ALLOWED_REQUEST_HEADERS.contains(lower)
                    || (lower.startsWith("x-") && !lower.startsWith("x-forwarded-"));
            if (allowed && !BLOCKED_REQUEST_HEADERS.contains(lower)) {
                filtered.put(name, value);
            }
        }
        return filtered;
    }

    /** Safe subset of response headers, multi-values joined with {@code ", "}. */
    static Map<String, String> filterResponseHeaders(HttpHeaders headers) {
        Map<String, String> filtered = new LinkedHashMap<>();
        if (headers == null) return filtered;
        headers.forEach((name, values) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            boolean allowed = ALLOWED_RESPONSE_HEADERS.contains(lower)
                    || lower.startsWith("x-ratelimit-") || lower.startsWith("ratelimit-");
            if (allowed && values != null && !values.isEmpty()) {
                filtered.put(lower, String.join(", ", values));
            }
        });
        return filtered;
    }
}
