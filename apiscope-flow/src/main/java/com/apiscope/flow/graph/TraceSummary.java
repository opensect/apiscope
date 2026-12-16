package com.apiscope.flow.graph;

/**
 * One recent trace touching a node or edge. {@code operationName} is the
 * representative span for the lookup (the service's earliest server span,
 * or the earliest matching client/db span for an edge);
 * {@code startEpochMs}/{@code durationMs}/{@code spanCount} describe the
 * whole trace as retained in the span store, and {@code status} is
 * {@code error} when any span in the trace errored.
 */
public record TraceSummary(
        String traceId,
        String operationName,
        long startEpochMs,
        long durationMs,
        String status,
        int spanCount
) {
}
