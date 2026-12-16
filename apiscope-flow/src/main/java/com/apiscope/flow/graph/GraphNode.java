package com.apiscope.flow.graph;

/**
 * One topology node: a service (local, peer-labelled, or seen in server
 * spans), an external HTTP target, or a database.
 *
 * @param id              stable node id: service name, peer label,
 *                        {@code host[:port]} for external targets, or
 *                        {@code db:<system>[.<name>]} for databases
 * @param label           display label (databases: {@code "<system> database"})
 * @param kind            {@code service|external|database}
 * @param state           {@code active} (traffic in the window),
 *                        {@code configured} (configured peer, no traffic
 *                        in the window), or {@code idle} (the local
 *                        service with no traffic in the window)
 * @param errorRate       errors / requests, 0 when there were no requests
 * @param avgMs           mean span duration in milliseconds
 * @param p95Ms           95th-percentile span duration (nearest-rank)
 * @param lastSeenEpochMs newest contributing span start, null if none
 */
public record GraphNode(
        String id,
        String label,
        String kind,
        String state,
        long requests,
        long errors,
        double errorRate,
        double avgMs,
        long p95Ms,
        Long lastSeenEpochMs
) {
}
