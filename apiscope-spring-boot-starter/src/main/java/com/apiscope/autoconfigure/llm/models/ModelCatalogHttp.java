package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.ModelCatalogException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * One authenticated GET against a provider's list-models API, with every
 * failure mapped to a plain-English {@link ModelCatalogException}. The
 * upstream response body is never included in messages (it can echo
 * request details), and headers — which carry the API key — are never
 * logged, and the body is streamed with a hard size cap instead of
 * being buffered whole. An interface so catalogue tests can substitute
 * a fake transport
 * instead of touching the network.
 */
interface ModelCatalogHttp {

    /** Max catalogue response body; longer answers are an upstream error. */
    int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;

    /**
     * GET {@code url} and return the response body on HTTP 200.
     *
     * @param providerLabel display name for error messages, e.g. "Gemini"
     */
    String get(String url, Map<String, String> headers,
               int timeoutSeconds, String providerLabel);

    /** JDK HttpClient implementation; one client per call keeps timeouts exact. */
    static ModelCatalogHttp jdk() {
        return (url, headers, timeoutSeconds, providerLabel) -> {
            if (timeoutSeconds <= 0) {
                throw new ModelCatalogException(
                        ModelCatalogException.Kind.NOT_CONFIGURED,
                        "The model-list timeout must be a positive number of "
                                + "seconds — check "
                                + "apiscope.llm.models-timeout-seconds.");
            }
            URI uri;
            try {
                uri = URI.create(url);
                if (uri.getScheme() == null || uri.getHost() == null) {
                    throw new IllegalArgumentException("not an absolute URL");
                }
            } catch (IllegalArgumentException ex) {
                throw new ModelCatalogException(
                        ModelCatalogException.Kind.NOT_CONFIGURED,
                        "The configured " + providerLabel + " base URL is not a valid "
                                + "URL — check apiscope.llm.base-url.");
            }
            // Validate header values first so a key with line breaks is
            // reported as a key problem, not misreported as a bad URL.
            if (headers != null) {
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    String value = header.getValue();
                    if (value == null || hasControlChars(value)) {
                        throw new ModelCatalogException(
                                ModelCatalogException.Kind.NOT_CONFIGURED,
                                "The configured " + providerLabel + " API key "
                                        + "contains line breaks or control "
                                        + "characters — check the key value "
                                        + "for stray whitespace and try again.");
                    }
                }
            }
            try (HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                    // Direct to the configured provider endpoint: the request
                    // carries the API key, so it must not silently route
                    // through an ambient system proxy.
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .build()) {
                HttpRequest.Builder request = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        .header("Accept", "application/json")
                        .GET();
                if (headers != null) {
                    headers.forEach(request::header);
                }
                HttpResponse<InputStream> response = client.send(request.build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream body = response.body()) {
                    ModelCatalogException failure =
                            failureForStatus(response.statusCode(), providerLabel);
                    if (failure != null) throw failure;
                    return readCapped(body, providerLabel);
                }
            } catch (HttpTimeoutException ex) {
                throw unreachable(providerLabel, "timed out");
            } catch (IOException ex) {
                throw unreachable(providerLabel, "could not be reached");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw unreachable(providerLabel, "was interrupted");
            }
        };
    }

    /** Stream the body with a hard cap; never buffer it whole first. */
    static String readCapped(InputStream body, String providerLabel)
            throws IOException {
        byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_RESPONSE_BYTES) {
            throw new ModelCatalogException(
                    ModelCatalogException.Kind.UPSTREAM_ERROR,
                    providerLabel + " returned a model list that is "
                            + "too large to read safely — try again shortly.");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }

    /**
     * Maps an upstream HTTP status to its plain-English failure, or
     * {@code null} for 200. Separate from the socket call so the mapping
     * is unit-testable without a server. Messages never include the
     * upstream body or the API key.
     */
    static ModelCatalogException failureForStatus(int status, String providerLabel) {
        return switch (status) {
            case 200 -> null;
            case 401, 403 -> new ModelCatalogException(
                    ModelCatalogException.Kind.KEY_REJECTED,
                    providerLabel + " rejected the API key — check that the "
                            + "configured key is correct and active, then try again.");
            case 400 -> new ModelCatalogException(
                    ModelCatalogException.Kind.UPSTREAM_ERROR,
                    providerLabel + " rejected the model-list request as "
                            + "invalid (HTTP 400) — check apiscope.llm.base-url "
                            + "points at the provider's API, then try again.");
            case 429 -> new ModelCatalogException(
                    ModelCatalogException.Kind.UPSTREAM_ERROR,
                    providerLabel + " rate-limited the model list request — "
                            + "wait a moment and try again.");
            default -> new ModelCatalogException(
                    ModelCatalogException.Kind.UPSTREAM_ERROR,
                    providerLabel + " returned an error (HTTP " + status
                            + ") while listing models — try again shortly.");
        };
    }

    private static ModelCatalogException unreachable(String providerLabel, String what) {
        return new ModelCatalogException(ModelCatalogException.Kind.UNREACHABLE,
                providerLabel + " " + what + " while listing models — check the "
                        + "network connection and the configured base URL, then retry.");
    }
}
