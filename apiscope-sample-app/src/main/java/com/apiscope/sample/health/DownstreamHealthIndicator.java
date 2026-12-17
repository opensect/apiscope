package com.apiscope.sample.health;

import com.apiscope.sample.config.DownstreamProperties;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/**
 * Actuator health contribution for the downstream billing service: pings
 * its {@code /api/v1/billing/ping} endpoint with a short timeout and
 * reports UP/DOWN under {@code /actuator/health} as the
 * {@code downstream} component. Real services expose dependency health
 * exactly like this — and keep the check cheap and non-recursive (ping,
 * not the downstream's own health endpoint). The ping uses the configured
 * downstream read timeout, not a hardcoded value. It belongs to the
 * readiness health group only (see application.properties), so a down
 * downstream fails readiness — not liveness, which would restart-loop
 * this instance for somebody else's outage.
 */
@Component
public class DownstreamHealthIndicator implements HealthIndicator {

    private final DownstreamProperties properties;
    private final HttpClient httpClient;

    public DownstreamHealthIndicator(DownstreamProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
    }

    @Override
    public Health health() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.baseUrl() + "/api/v1/billing/ping"))
                    .timeout(properties.readTimeout())
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() == 200) {
                return Health.up().withDetail("downstream", "reachable").build();
            }
            return Health.down()
                    .withDetail("downstream", "ping returned " + response.statusCode())
                    .build();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Health.down().withDetail("downstream", "health check interrupted").build();
        } catch (Exception ex) {
            return Health.down()
                    .withDetail("downstream", "unreachable: " + ex.getClass().getSimpleName())
                    .build();
        }
    }
}
