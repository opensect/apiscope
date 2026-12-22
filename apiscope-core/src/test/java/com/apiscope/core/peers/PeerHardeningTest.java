package com.apiscope.core.peers;

import com.apiscope.core.aiservice.DocumentSyncService;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.peers.PeerTestSupport.FakeTransport;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.apiscope.core.peers.PeerTestSupport.endpoint;
import static com.apiscope.core.peers.PeerTestSupport.props;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Audit hardening for peers: label identity collisions, parallel
 * fetch with an overall deadline, and truncation surfacing.
 */
class PeerHardeningTest {

    private static final Instant NOW = Instant.parse("2026-12-16T06:00:00Z");
    private final FakeTransport transport = new FakeTransport();
    private final List<ApiEndpointMetadata> local =
            List.of(endpoint("payments", "GET", "/api/users"));

    private AggregatedEndpointRepository repository(
            ApiScopeProperties properties) {
        var ref = new AtomicReference<>(properties);
        return new AggregatedEndpointRepository(
                () -> local, ref::get, mock(DocumentSyncService.class),
                new PeerEndpointClient(transport), new StandardEnvironment(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void duplicateAndLocalPeerLabelsAreRejected() {
        var peers = PeerConfigParser.parse(List.of(
                "billing=http://a.internal:8080",
                "Billing=http://b.internal:8080",
                "local=http://c.internal:8080",
                "LOCAL=http://d.internal:8080",
                "shipping=http://e.internal:8080"));
        assertThat(peers).extracting(PeerConfig::displayLabel)
                .containsExactly("billing", "shipping");
    }

    @Test
    void generatedLabelsDoNotCollideWithConfiguredOnes() {
        var peers = PeerConfigParser.parse(List.of(
                "http://a.internal:8080",
                "peer-1=http://b.internal:8080"));
        assertThat(peers).extracting(PeerConfig::displayLabel)
                .doesNotHaveDuplicates()
                .contains("peer-1");
    }

    @Test
    void peersAreFetchedInParallel() {
        transport.handler = uri -> {
            sleep(400);
            return FakeTransport.respond(200, "[]");
        };
        var repository = repository(props(List.of(
                "a=http://a.internal:8080",
                "b=http://b.internal:8080",
                "c=http://c.internal:8080"), null));
        long started = System.nanoTime();
        repository.refreshPeers();
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        // Sequential would take ~1200 ms.
        assertThat(elapsedMs).isLessThan(900);
        assertThat(repository.peerStatus().peers())
                .allSatisfy(peer -> assertThat(peer.state())
                        .isEqualTo("reachable"));
    }

    @Test
    void overallDeadlineBoundsSlowPeer() {
        transport.handler = uri -> {
            if (uri.getHost().startsWith("slow")) sleep(3000);
            return FakeTransport.respond(200, "[]");
        };
        var index = new ApiScopeProperties.Index(300, 5, 1024, 1);
        var repository = repository(PeerTestSupport.props(List.of(
                "slow=http://slow.internal:8080",
                "fast=http://fast.internal:8080"),
                null, List.of(), null, index));
        long started = System.nanoTime();
        repository.refreshPeers();
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertThat(elapsedMs).isLessThan(2500);
        var peers = repository.peerStatus().peers();
        assertThat(peers.get(0).state()).isEqualTo("unreachable");
        assertThat(peers.get(1).state()).isEqualTo("reachable");
    }

    @Test
    void truncationIsSurfacedInPeerStatus() {
        String longDescription = "x".repeat(5000);
        transport.respondWith("[{\"path\": \"/api/users\", "
                + "\"httpMethod\": \"GET\", \"controllerName\": \"C\", "
                + "\"methodName\": \"users\", \"description\": \""
                + longDescription + "\"}]");
        var repository = repository(props(
                List.of("billing=http://billing.internal:8080"), null));
        repository.refreshPeers();
        var peer = repository.peerStatus().peers().get(0);
        assertThat(peer.state()).isEqualTo("reachable");
        assertThat(peer.truncated()).isTrue();
    }

    private static void sleep(long millis) throws PeerFetchException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PeerFetchException("interrupted");
        }
    }
}
