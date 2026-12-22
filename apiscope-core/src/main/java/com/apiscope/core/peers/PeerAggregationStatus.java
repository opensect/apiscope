package com.apiscope.core.peers;

import java.time.Instant;
import java.util.List;

/**
 * Peer aggregation snapshot for the status endpoint. Labels are the
 * configured label or {@code peer-N}; peer URLs, host names and the peer
 * token are never included.
 *
 * @param configured     whether any valid peer is configured
 * @param totalEndpoints endpoints currently contributed by all peers
 *                       (last-known counts for stale peers included)
 * @param peers          one entry per configured peer, in config order
 */
public record PeerAggregationStatus(boolean configured, int totalEndpoints,
                                    List<PeerInfo> peers) {

    public PeerAggregationStatus {
        peers = peers == null ? List.of() : List.copyOf(peers);
    }

    public static PeerAggregationStatus none() {
        return new PeerAggregationStatus(false, 0, List.of());
    }

    /**
     * One peer's state: {@code pending} before the first fetch finishes,
     * {@code reachable} when the last fetch succeeded, {@code stale} when
     * the last fetch failed but last-known endpoints are still served, and
     * {@code unreachable} when no fetch has ever succeeded.
     * {@code lastFetchedAt} is the last successful fetch, or null.
     */
    public record PeerInfo(String label, String state, int endpointCount,
                           Instant lastFetchedAt, boolean truncated) {

        /** Compatibility constructor predating the truncation flag. */
        public PeerInfo(String label, String state, int endpointCount,
                        Instant lastFetchedAt) {
            this(label, state, endpointCount, lastFetchedAt, false);
        }
    }
}
