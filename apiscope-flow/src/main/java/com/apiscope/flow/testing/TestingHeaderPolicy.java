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
            "x-flow-trace-id",
            // URL/method/client-IP smuggling headers some frameworks and
            // proxies honour — never forward them into the host app.
            "x-original-url", "x-rewrite-url", "x-http-method-override",
            "x-http-method", "x-method-override", "x-client-ip",
            "x-cluster-client-ip", "x-forwarded-host", "x-forwarded-proto",
            "x-forwarded-port", "forwarded");

    static final int MAX_HEADER_NAME_CHARS = 128;
    static final int MAX_HEADER_VALUE_CHARS = 8192;

    private static final Set<String> ALLOWED_RESPONSE_HEADERS = Set.of(
            "content-type", "location", "cache-control", "etag", "expires",
            "last-modified", "retry-after", "www-authenticate", "x-request-id",
            "x-correlation-id");

    private TestingHeaderPolicy() {}

    /**
     * Filters user-supplied request headers. Names are deduplicated
     * case-insensitively (last value wins) so {@code X-Api-Key} and
     * {@code x-api-key} can never both be sent.
     *
     * @throws IllegalArgumentException on a malformed/oversized header
     *                                  name or a value containing
     *                                  control characters (injection)
     */
    static Map<String, String> filterRequestHeaders(Map<String, String> headers) {
        Map<String, String> filtered = new LinkedHashMap<>();
        if (headers == null) return filtered;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null || name.length() > MAX_HEADER_NAME_CHARS
                    || !name.matches("[A-Za-z0-9-]+")) {
                throw new IllegalArgumentException("Invalid header name: "
                        + (name == null ? "null"
                                : name.substring(0, Math.min(name.length(), 64))));
            }
            if (value == null) continue;
            if (value.length() > MAX_HEADER_VALUE_CHARS) {
                throw new IllegalArgumentException("Header value is too long "
                        + "(max " + MAX_HEADER_VALUE_CHARS + " characters): " + name);
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if ((c < 0x20 && c != '\t') || c == 0x7F) {
                    throw new IllegalArgumentException(
                            "Header value must not contain line breaks or "
                                    + "control characters: " + name);
                }
            }
            String lower = name.toLowerCase(Locale.ROOT);
            // M8: no x-apiscope-* header is ever forwarded (admin token,
            // peer token, or any future internal header), not just the
            // ones named in the blocklist.
            boolean allowed = ALLOWED_REQUEST_HEADERS.contains(lower)
                    || (lower.startsWith("x-") && !lower.startsWith("x-forwarded-")
                            && !lower.startsWith("x-apiscope-"));
            if (allowed && !BLOCKED_REQUEST_HEADERS.contains(lower)) {
                filtered.keySet().removeIf(
                        existing -> existing.equalsIgnoreCase(name));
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
