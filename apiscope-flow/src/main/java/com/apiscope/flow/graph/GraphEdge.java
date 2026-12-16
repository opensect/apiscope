package com.apiscope.flow.graph;

import java.util.List;

/**
 * One directed topology edge: calls from {@code source} (a service) to
 * {@code target} (a node id), aggregated from client spans
 * ({@code kind=http}) or database spans ({@code kind=db}) in the window.
 */
public record GraphEdge(
        String id,
        String source,
        String target,
        String kind,
        long requests,
        long errors,
        double errorRate,
        double avgMs,
        long p95Ms,
        Long lastSeenEpochMs,
        List<OperationStats> operations
) {
    public GraphEdge {
        operations = operations == null ? List.of() : List.copyOf(operations);
    }
}
