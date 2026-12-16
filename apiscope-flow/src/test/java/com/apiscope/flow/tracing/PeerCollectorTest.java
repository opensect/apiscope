package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PeerCollectorTest {

    private Span span(String traceId, String spanId, String service, long start) {
        return new Span(traceId, spanId, null, service, "op", "server",
                start, start + 5, 5, "ok", Map.of());
    }

    @Test
    void mergesDedupesAndSortsAcrossPeers() {
        String traceId = TraceParent.newTraceId();
        Span local = span(traceId, "0000000000000001", "payment", 10);
        Span remote = span(traceId, "0000000000000002", "billing", 5);
        Span duplicate = span(traceId, "0000000000000001", "payment", 10);
        PeerCollector collector = new PeerCollector(
                List.of(new PeerCollector.Peer("billing", "http://billing:8080")),
                (peer, id) -> List.of(remote, duplicate));

        var merged = collector.collect(traceId, List.of(local));

        assertThat(merged.spans()).extracting(Span::spanId)
                .containsExactly("0000000000000002", "0000000000000001");
        assertThat(merged.services()).containsExactly("billing", "payment");
        assertThat(merged.partial()).isFalse();
        assertThat(merged.missingPeers()).isEmpty();
    }

    @Test
    void peerFailureYieldsPartialResult() {
        String traceId = TraceParent.newTraceId();
        Span local = span(traceId, "0000000000000001", "payment", 10);
        PeerCollector collector = new PeerCollector(
                List.of(new PeerCollector.Peer("billing", "http://billing:8080"),
                        new PeerCollector.Peer("user", "http://user:8080")),
                (peer, id) -> {
                    if (peer.label().equals("billing")) throw new IOException("down");
                    return List.of(span(traceId, "0000000000000002", "user", 12));
                });

        var merged = collector.collect(traceId, List.of(local));

        assertThat(merged.partial()).isTrue();
        assertThat(merged.missingPeers()).containsExactly("billing");
        assertThat(merged.spans()).hasSize(2);
    }

    @Test
    void peerParsingLabelsAndValidation() {
        var peers = PeerCollector.parsePeers(List.of(
                "billing=http://billing:8080/",
                "http://user:8080",
                "ftp://bad:21",
                "http://user:pass@evil:8080",
                "not a url"));

        // Unlabelled peers are peer-N: host names are never exposed.
        assertThat(peers).extracting(PeerCollector.Peer::label)
                .containsExactly("billing", "peer-2");
        assertThat(peers.get(0).baseUrl()).isEqualTo("http://billing:8080");
    }
}
