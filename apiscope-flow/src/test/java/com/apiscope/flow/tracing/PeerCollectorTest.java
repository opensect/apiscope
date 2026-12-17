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
    void sameSpanIdAcrossServicesKeptAndEmptySpanIdsDropped() {
        String traceId = TraceParent.newTraceId();
        PeerCollector collector = new PeerCollector(
                List.of(new PeerCollector.Peer("billing", "http://billing:8080")),
                (peer, id) -> List.of(
                        span(traceId, "0000000000000001", "billing", 5),
                        span(traceId, "", "billing", 6),
                        span(traceId, "0000000000000001", "billing", 7)));
        var merged = collector.collect(traceId,
                List.of(span(traceId, "0000000000000001", "payment", 10)));
        assertThat(merged.spans()).hasSize(2);
        assertThat(merged.services()).containsExactly("billing", "payment");
    }

    @Test
    void duplicatePeerLabelsMadeUniqueAndPeerCapApplied() {
        var peers = PeerCollector.parsePeers(List.of(
                "billing=http://a:8080", "billing=http://b:8080"));
        assertThat(peers).extracting(PeerCollector.Peer::label)
                .containsExactly("billing", "billing-2");

        java.util.List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) many.add("http://peer" + i + ":8080");
        assertThat(PeerCollector.parsePeers(many))
                .hasSize(PeerCollector.MAX_PEERS);
    }

    @Test
    void answerWithoutSpansListIsPartialNotEmpty() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> PeerCollector.parseSpans(mapper, "{\"serviceName\":\"x\"}"))
                .isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> PeerCollector.parseSpans(mapper, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThat(PeerCollector.parseSpans(mapper, "{\"spans\":[]}")).isEmpty();
    }

    @Test
    void slowPeerMissesOverallDeadline() {
        String traceId = TraceParent.newTraceId();
        PeerCollector collector = new PeerCollector(
                List.of(new PeerCollector.Peer("slow", "http://slow:8080")),
                (peer, id) -> {
                    Thread.sleep(5_000);
                    return List.of();
                }, 200);
        long start = System.currentTimeMillis();
        var merged = collector.collect(traceId, List.of());
        assertThat(System.currentTimeMillis() - start).isLessThan(3_000);
        assertThat(merged.partial()).isTrue();
        assertThat(merged.missingPeers()).containsExactly("slow");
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
