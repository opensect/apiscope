package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.ModelCatalogException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;

/**
 * One authenticated GET against a provider's list-models API, with every
 * failure mapped to a plain-English {@link ModelCatalogException}. The
 * upstream response body is never included in messages (it can echo
 * request details), and headers — which carry the API key — are never
 * logged. An interface so catalogue tests can substitute a fake transport
 * instead of touching the network.
 */
interface ModelCatalogHttp {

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
            try (HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                    // Direct to the configured provider endpoint: the request
                    // carries the API key, so it must not silently route
                    // through an ambient system proxy.
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .build()) {
                HttpRequest.Builder request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        .header("Accept", "application/json")
                        .GET();
                headers.forEach(request::header);
                HttpResponse<String> response = client.send(request.build(),
                        HttpResponse.BodyHandlers.ofString());
                ModelCatalogException failure =
                        failureForStatus(response.statusCode(), providerLabel);
                if (failure != null) throw failure;
                return response.body();
            } catch (HttpTimeoutException ex) {
                throw unreachable(providerLabel, "timed out");
            } catch (IOException ex) {
                throw unreachable(providerLabel, "could not be reached");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw unreachable(providerLabel, "was interrupted");
            } catch (IllegalArgumentException ex) {
                // Malformed configured base URL — a config problem, not upstream.
                throw new ModelCatalogException(
                        ModelCatalogException.Kind.NOT_CONFIGURED,
                        "The configured " + providerLabel + " base URL is not a valid "
                                + "URL — check apiscope.llm.base-url.");
            }
        };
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
            case 400, 401, 403 -> new ModelCatalogException(
                    ModelCatalogException.Kind.KEY_REJECTED,
                    providerLabel + " rejected the API key — check that the "
                            + "configured key is correct and active, then try again.");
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
