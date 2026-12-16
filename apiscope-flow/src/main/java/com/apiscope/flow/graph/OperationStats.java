package com.apiscope.flow.graph;

/**
 * Traffic for one operation (span operation name) on a node or edge,
 * busiest first. Capped per node/edge so responses stay bounded.
 */
public record OperationStats(
        String operationName,
        long requests,
        long errors,
        double avgMs,
        long p95Ms
) {
}
