package com.apiscope.core.graph;

import java.util.List;

/**
 * Endpoint traffic time-series returned by
 * {@code GET /apiscope/api/graph/traffic?windowMinutes=}.
 *
 * <p>Traffic is recorded in memory by a servlet filter, bucketed by
 * {@code bucketSeconds} and retained for {@code retentionBuckets}
 * buckets per endpoint, so the series only covers traffic since the app
 * started (and only within the retention window). Endpoints are keyed by
 * HTTP method + matched path pattern (for example
 * {@code GET /api/users/{id}}), never by raw URL, and APIScope's own
 * {@code /apiscope/**} and {@code /actuator/**} paths are not recorded.
 * {@code errorRate} is a 0–1 fraction of 5xx responses; {@code p95Ms}
 * is computed from a bounded per-bucket duration sample, so it is
 * approximate under very heavy traffic. {@code truncated} means the
 * {@code apiscope.graph.traffic-max-endpoints} cap was hit and newer
 * endpoints are not being tracked.</p>
 */
public record TrafficResponse(
        long generatedAtEpochMs,
        int windowMinutes,
        List<Integer> windowOptionsMinutes,
        int bucketSeconds,
        int retentionBuckets,
        int refreshSeconds,
        boolean truncated,
        List<Endpoint> endpoints
) {
    public TrafficResponse {
        windowOptionsMinutes = windowOptionsMinutes == null
                ? List.of() : List.copyOf(windowOptionsMinutes);
        endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
    }

    /** Traffic for one method + path pattern inside the window. */
    public record Endpoint(
            String method,
            String path,
            long totalRequests,
            long totalErrors,
            double errorRate,
            double avgMs,
            double p95Ms,
            List<Bucket> buckets
    ) {
        public Endpoint {
            buckets = buckets == null ? List.of() : List.copyOf(buckets);
        }
    }

    /** One time bucket; only buckets that saw traffic are returned. */
    public record Bucket(
            long startEpochMs,
            long requests,
            long errors,
            double avgMs
    ) {}
}
