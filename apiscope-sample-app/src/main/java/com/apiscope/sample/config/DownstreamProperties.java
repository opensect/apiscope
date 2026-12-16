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
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "http://localhost:8080";
        }
        baseUrl = baseUrl.trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            readTimeout = Duration.ofSeconds(5);
        }
    }
}
