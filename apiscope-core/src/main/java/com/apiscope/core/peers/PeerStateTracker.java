package com.apiscope.core.peers;

import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Last-known state per configured peer. A failed fetch keeps the
 * previously fetched endpoints (marked {@code stale} once the peer has
 * been reachable, {@code unreachable} when it never has); reconciling
 * against a configuration without a peer drops that peer and its
 * endpoints so the next ingest deletes its documents.
 */
final class PeerStateTracker {

    private static final class State {
        private PeerConfig config;
        private List<ApiEndpointMetadata> endpoints = List.of();
        private String state = "pending";
        private Instant lastFetchedAt;
        private boolean everReachable;
        private boolean truncated;

        private State(PeerConfig config) {
            this.config = config;
        }
    }

    private final Map<String, State> byKey = new LinkedHashMap<>();
    private long version;

    /** Aligns tracked peers with the configuration; true when it changed. */
    synchronized boolean reconcile(List<PeerConfig> configs) {
        boolean changed = false;
        Map<String, State> next = new LinkedHashMap<>();
        for (PeerConfig config : configs) {
            State state = byKey.get(config.key());
            if (state == null) {
                state = new State(config);
                changed = true;
            } else {
                state.config = config;
            }
            next.put(config.key(), state);
        }
        if (next.size() != byKey.size()) changed = true;
        byKey.clear();
        byKey.putAll(next);
        if (changed) version++;
        return changed;
    }

    synchronized void recordSuccess(PeerConfig config,
                                    List<ApiEndpointMetadata> endpoints,
                                    Instant fetchedAt) {
        recordSuccess(config, endpoints, fetchedAt, false);
    }

    synchronized void recordSuccess(PeerConfig config,
                                    List<ApiEndpointMetadata> endpoints,
                                    Instant fetchedAt, boolean truncated) {
        State state = stateFor(config);
        state.truncated = truncated;
        state.endpoints = List.copyOf(endpoints);
        state.state = "reachable";
        state.everReachable = true;
        state.lastFetchedAt = fetchedAt;
        version++;
    }

    synchronized void recordFailure(PeerConfig config) {
        State state = stateFor(config);
        state.state = state.everReachable ? "stale" : "unreachable";
        version++;
    }

    private State stateFor(PeerConfig config) {
        State state = byKey.computeIfAbsent(config.key(), key -> new State(config));
        state.config = config;
        return state;
    }

    synchronized List<ApiEndpointMetadata> peerEndpoints() {
        List<ApiEndpointMetadata> endpoints = new ArrayList<>();
        byKey.values().forEach(state -> endpoints.addAll(state.endpoints));
        return List.copyOf(endpoints);
    }

    synchronized PeerAggregationStatus snapshot() {
        List<PeerAggregationStatus.PeerInfo> peers = new ArrayList<>();
        int total = 0;
        for (State state : byKey.values()) {
            total += state.endpoints.size();
            peers.add(new PeerAggregationStatus.PeerInfo(
                    state.config.displayLabel(), state.state,
                    state.endpoints.size(), state.lastFetchedAt,
                    state.truncated));
        }
        return new PeerAggregationStatus(!peers.isEmpty(), total, peers);
    }

    synchronized boolean isEmpty() {
        return byKey.isEmpty();
    }

    synchronized long version() {
        return version;
    }
}
