package com.apiscope.flow.graph;

import java.util.List;

/**
 * {@code GET /apiscope/api/graph/node} response: window stats and the
 * operation breakdown for one node, plus the newest traces it appears
 * in. An unknown service returns zeroed stats rather than an error, so
 * the UI can render an empty state.
 */
public record NodeDetailResponse(
        String service,
        String label,
        String kind,
        String state,
        int windowMinutes,
        long requests,
        long errors,
        double errorRate,
        double avgMs,
        long p95Ms,
        List<OperationStats> operations,
        List<TraceSummary> recentTraces
) {
    public NodeDetailResponse {
        operations = operations == null ? List.of() : List.copyOf(operations);
        recentTraces = recentTraces == null ? List.of() : List.copyOf(recentTraces);
    }
}
