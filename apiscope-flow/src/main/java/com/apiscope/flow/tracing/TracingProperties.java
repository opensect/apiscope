package com.apiscope.flow.tracing;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * Distributed tracing settings — maps to {@code apiscope.tracing.*}.
 * Tracing is opt-in ({@code enabled=false} by default). Peer entries are
 * base URLs, optionally labelled: {@code billing=http://billing:8080}.
 * The shared {@code apiscope.peers} / {@code apiscope.peer-token} settings
 * win over these tracing-specific ones when set (resolved in the
 * auto-configuration, since flow has no core dependency). The peer token
 * is never logged or returned by any endpoint.
 */
@ConfigurationProperties(prefix = "apiscope.tracing")
public record TracingProperties(
        @DefaultValue("false") boolean enabled,
        String serviceName,
        List<String> peers,
        String peerToken,
        @DefaultValue("1.0") double samplingRatio,
        @DefaultValue("10000") int maxSpans,
        @DefaultValue("2") int peerTimeoutSeconds,
        String peerProxy,
        List<String> peerNoProxy
) {

    /** Upper bounds mirror the core module's validated definitions. */
    public static final int MAX_SPANS_LIMIT = 1_000_000;
    public static final int MAX_PEER_TIMEOUT_SECONDS = 30;

    @ConstructorBinding
    public TracingProperties {
        peers = peers == null ? List.of() : List.copyOf(peers);
        peerToken = peerToken == null || peerToken.isBlank()
                ? null : peerToken.trim();
        // NaN / out-of-range is a configuration error, rejected exactly
        // as the core module rejects it (never silently reinterpreted).
        if (!(samplingRatio >= 0.0 && samplingRatio <= 1.0)) {
            throw new IllegalArgumentException(
                    "apiscope.tracing.sampling-ratio must be between 0 and 1");
        }
        maxSpans = Math.max(100, Math.min(MAX_SPANS_LIMIT, maxSpans));
        peerTimeoutSeconds = Math.max(1,
                Math.min(MAX_PEER_TIMEOUT_SECONDS, peerTimeoutSeconds));
        peerProxy = peerProxy == null || peerProxy.isBlank()
                ? null : peerProxy.trim();
        peerNoProxy = peerNoProxy == null ? List.of()
                : peerNoProxy.stream()
                        .filter(entry -> entry != null && !entry.isBlank())
                        .map(String::trim).toList();
    }

    /** Compatibility constructor predating peer proxy settings. */
    public TracingProperties(boolean enabled, String serviceName,
                             List<String> peers, String peerToken,
                             double samplingRatio, int maxSpans,
                             int peerTimeoutSeconds) {
        this(enabled, serviceName, peers, peerToken, samplingRatio,
                maxSpans, peerTimeoutSeconds, null, List.of());
    }

    /** Copy with the effective (shared-or-tracing) peers and peer token. */
    public TracingProperties withPeersAndToken(List<String> effectivePeers,
                                               String effectivePeerToken) {
        return new TracingProperties(enabled, serviceName, effectivePeers,
                effectivePeerToken, samplingRatio, maxSpans,
                peerTimeoutSeconds, peerProxy, peerNoProxy);
    }

    /** Copy with shared apiscope.peer-proxy settings applied. */
    public TracingProperties withPeerProxy(String proxy,
                                           List<String> noProxy) {
        return new TracingProperties(enabled, serviceName, peers,
                peerToken, samplingRatio, maxSpans, peerTimeoutSeconds,
                proxy != null ? proxy : peerProxy,
                noProxy != null && !noProxy.isEmpty()
                        ? noProxy : peerNoProxy);
    }

    public static TracingProperties defaults() {
        return new TracingProperties(false, null, List.of(), null, 1.0,
                10000, 2, null, List.of());
    }

    @Override
    public String toString() {
        return "TracingProperties[enabled=" + enabled + ", serviceName=" + serviceName
                + ", peerCount=" + peers.size()
                + ", peerToken=" + (peerToken == null ? "unset" : "***")
                + ", samplingRatio=" + samplingRatio + ", maxSpans=" + maxSpans
                + ", peerTimeoutSeconds=" + peerTimeoutSeconds
                + ", peerProxy=" + (peerProxy == null ? "unset" : "set")
                + "]";
    }
}
