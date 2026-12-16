package com.apiscope.flow.graph;

import java.util.List;

/**
 * {@code GET /apiscope/api/graph/edge-traces} response: the newest
 * traces containing a client/db span from {@code source} to
 * {@code target} (a topology node id) inside the window.
 */
public record EdgeTracesResponse(
        String source,
        String target,
        int windowMinutes,
        List<TraceSummary> traces
) {
    public EdgeTracesResponse {
        traces = traces == null ? List.of() : List.copyOf(traces);
    }
}
