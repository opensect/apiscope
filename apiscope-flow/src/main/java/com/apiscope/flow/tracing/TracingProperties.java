package com.apiscope.flow.tracing;

import org.springframework.boot.context.properties.ConfigurationProperties;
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
        @DefaultValue("2") int peerTimeoutSeconds
) {

    public TracingProperties {
        peers = peers == null ? List.of() : List.copyOf(peers);
        samplingRatio = Math.max(0.0, Math.min(1.0, samplingRatio));
        maxSpans = Math.max(100, maxSpans);
        peerTimeoutSeconds = Math.max(1, peerTimeoutSeconds);
    }

    /** Copy with the effective (shared-or-tracing) peers and peer token. */
    public TracingProperties withPeersAndToken(List<String> effectivePeers,
                                               String effectivePeerToken) {
        return new TracingProperties(enabled, serviceName, effectivePeers,
                effectivePeerToken, samplingRatio, maxSpans, peerTimeoutSeconds);
    }

    public static TracingProperties defaults() {
        return new TracingProperties(false, null, List.of(), null, 1.0, 10000, 2);
    }

    @Override
    public String toString() {
        return "TracingProperties[enabled=" + enabled + ", serviceName=" + serviceName
                + ", peerCount=" + peers.size()
                + ", peerToken=" + (peerToken == null ? "unset" : "***")
                + ", samplingRatio=" + samplingRatio + ", maxSpans=" + maxSpans
                + ", peerTimeoutSeconds=" + peerTimeoutSeconds + "]";
    }
}
