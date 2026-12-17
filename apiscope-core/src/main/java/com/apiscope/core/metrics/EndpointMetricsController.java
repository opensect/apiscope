package com.apiscope.core.metrics;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.metrics.MetricsEndpoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Proxies Micrometer's {@code http.server.requests} metric for a specific endpoint
 * to the APIScope UI. Avoids exposing actuator publicly or hitting CORS issues.
 *
 * Only registered when {@code MetricsEndpoint} is on the classpath
 * (i.e. {@code spring-boot-starter-actuator} is a dependency of the host app).
 *
 * GET /apiscope/api/endpoint-metrics?uri=/api/v1/users&amp;method=GET
 *
 * Response:
 * {
 *   "avgResponseMs": 24.3,
 *   "successRate": 99.1,
 *   "totalRequests": 412,
 *   "available": true
 * }
 */
@RestController
@RequestMapping("/apiscope/api/endpoint-metrics")
@ConditionalOnClass(MetricsEndpoint.class)
public class EndpointMetricsController {

    private static final Logger log = LoggerFactory.getLogger(EndpointMetricsController.class);

    private static final Set<String> METHODS = Set.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final int MAX_URI_LENGTH = 1000;

    private final ObjectProvider<MetricsEndpoint> metricsEndpointProvider;
    private final EndpointRepository endpointRepository;

    @Autowired
    public EndpointMetricsController(
            ObjectProvider<MetricsEndpoint> metricsEndpointProvider,
            EndpointRepository endpointRepository) {
        this.metricsEndpointProvider = metricsEndpointProvider;
        this.endpointRepository = endpointRepository;
    }

    /** Compatibility constructor: without a repository nothing is served. */
    public EndpointMetricsController(ObjectProvider<MetricsEndpoint> metricsEndpointProvider) {
        this(metricsEndpointProvider, null);
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getMetrics(
            @RequestParam("uri") String uri,
            @RequestParam("method") String method) {
        // Only scanned endpoint patterns may be probed: arbitrary uri /
        // method tags would turn this into a general metrics oracle.
        String normalisedMethod = method == null ? ""
                : method.trim().toUpperCase(Locale.ROOT);
        if (!METHODS.contains(normalisedMethod) || uri == null
                || uri.isBlank() || uri.length() > MAX_URI_LENGTH
                || !isScannedEndpoint(uri, normalisedMethod)) {
            return ResponseEntity.ok(unavailable());
        }
        method = normalisedMethod;
        // The actuator class may be on the classpath while the metrics
        // endpoint bean is disabled or no registry exists — report
        // unavailable instead of failing host-app startup.
        MetricsEndpoint metricsEndpoint;
        try {
            metricsEndpoint = metricsEndpointProvider == null
                    ? null : metricsEndpointProvider.getIfAvailable();
        } catch (RuntimeException ex) {
            return ResponseEntity.ok(unavailable());
        }
        if (metricsEndpoint == null) return ResponseEntity.ok(unavailable());
        try {
            // Total count for this uri+method across all status codes
            MetricsEndpoint.MetricDescriptor all = metricsEndpoint.metric(
                    "http.server.requests",
                    List.of("uri:" + uri, "method:" + method)
            );

            if (all == null) return ResponseEntity.ok(unavailable());

            double totalCount = sampleValue(all, "COUNT");
            if (totalCount == 0) return ResponseEntity.ok(unavailable());

            double totalDuration = sampleValue(all, "TOTAL_TIME"); // seconds

            // Success count: Micrometer tags every 2xx response with
            // outcome:SUCCESS, which covers all success codes (not just
            // 200/201/202/204).
            double successCount = 0;
            MetricsEndpoint.MetricDescriptor success = metricsEndpoint.metric(
                    "http.server.requests",
                    List.of("uri:" + uri, "method:" + method, "outcome:SUCCESS")
            );
            if (success != null) successCount = sampleValue(success, "COUNT");

            double avgResponseMs = (totalDuration / totalCount) * 1000;
            double successRate   = (successCount / totalCount) * 100;

            return ResponseEntity.ok(Map.of(
                    "avgResponseMs",  Math.round(avgResponseMs * 10.0) / 10.0,
                    "successRate",    Math.round(successRate   * 10.0) / 10.0,
                    "totalRequests",  (long) totalCount,
                    "available",      true
            ));

        } catch (Exception ex) {
            // uri/method are validated scanned values here; log only the
            // failure type, never raw exception text.
            log.debug("[APIScope] Metrics not available for {} {} ({})",
                    method, uri, ex.getClass().getSimpleName());
            return ResponseEntity.ok(unavailable());
        }
    }

    /** True when uri+method exactly match a scanned endpoint pattern. */
    private boolean isScannedEndpoint(String uri, String method) {
        if (endpointRepository == null) return false;
        try {
            List<ApiEndpointMetadata> endpoints =
                    endpointRepository.getScannedEndpoints();
            if (endpoints == null) return false;
            for (ApiEndpointMetadata endpoint : endpoints) {
                if (endpoint != null && uri.equals(endpoint.path())
                        && (method.equalsIgnoreCase(endpoint.httpMethod())
                                || "ANY".equalsIgnoreCase(endpoint.httpMethod()))) {
                    return true;
                }
            }
        } catch (RuntimeException ex) {
            return false;
        }
        return false;
    }

    private static double sampleValue(MetricsEndpoint.MetricDescriptor metric, String statistic) {
        if (metric == null || metric.getMeasurements() == null) return 0;
        return metric.getMeasurements().stream()
                .filter(s -> statistic.equalsIgnoreCase(s.getStatistic().name()))
                .mapToDouble(MetricsEndpoint.Sample::getValue)
                .findFirst()
                .orElse(0);
    }

    private static Map<String, Object> unavailable() {
        return Map.of("available", false);
    }
}
