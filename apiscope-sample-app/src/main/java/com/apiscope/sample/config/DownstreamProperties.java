package com.apiscope.sample.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Where the service-to-service demo clients call — {@code sample.downstream.*}.
 *
 * <p>By default {@code base-url} points at this application's own address
 * (see {@code application.properties}: {@code http://localhost:${server.port}}),
 * so a single running instance demonstrates every client technique against
 * its own billing endpoints over real HTTP. Point it at a second instance
 * of this same app (different port / {@code spring.application.name}) and
 * the very same code becomes true cross-service calls — no code change,
 * which is exactly how a real downstream URL is externalised.</p>
 *
 * <p>Timeouts are mandatory in real projects: a downstream that hangs must
 * fail fast into the demo endpoints' graceful 502, never block a thread
 * forever.</p>
 */
@ConfigurationProperties(prefix = "sample.downstream")
public record DownstreamProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout) {

    public DownstreamProperties {
        baseUrl = normaliseBaseUrl(baseUrl);
        validateBaseUrl(baseUrl);
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            readTimeout = Duration.ofSeconds(5);
        }
    }

    /** Trimmed, trailing slashes stripped; blank falls back to the default. */
    static String normaliseBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "http://localhost:8080";
        }
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * Fail startup with a clear message on a URL no client could call,
     * instead of every demo endpoint failing later with a confusing 502.
     * Note the random-port caveat: with {@code server.port=0} the default
     * self-call URL points at port 0, so set
     * {@code sample.downstream.base-url} explicitly in that case.
     */
    private static void validateBaseUrl(String baseUrl) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(baseUrl);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("sample.downstream.base-url '"
                    + baseUrl + "' is not a valid URL, e.g. http://localhost:8081", ex);
        }
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalStateException("sample.downstream.base-url '"
                    + baseUrl + "' must start with http:// or https://");
        }
        if (uri.getHost() == null) {
            throw new IllegalStateException("sample.downstream.base-url '"
                    + baseUrl + "' has no host, e.g. http://localhost:8081");
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new IllegalStateException("sample.downstream.base-url '"
                    + baseUrl + "' must be a plain base URL without "
                    + "credentials, query or fragment");
        }
    }
}
