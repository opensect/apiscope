package com.apiscope.flow.graph;

import java.util.List;

/**
 * {@code GET /apiscope/api/graph/topology} response. {@code truncated}
 * means the {@code apiscope.graph.max-nodes} cap dropped nodes (the
 * local service and the busiest nodes are kept); {@code warnings} carries
 * plain-English notes for the UI (empty window, truncation).
 */
public record TopologyResponse(
        long generatedAtEpochMs,
        int windowMinutes,
        List<Integer> windowOptionsMinutes,
        int refreshSeconds,
        String localService,
        List<GraphNode> nodes,
        List<GraphEdge> edges,
        boolean truncated,
        List<String> warnings
) {
    public TopologyResponse {
        windowOptionsMinutes = windowOptionsMinutes == null
                ? List.of() : List.copyOf(windowOptionsMinutes);
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
