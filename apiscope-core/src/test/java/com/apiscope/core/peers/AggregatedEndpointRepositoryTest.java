package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.aiservice.DocumentSyncService;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class AggregatedEndpointRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-16T06:00:00Z");
    private static final String BILLING_USERS = """
            [{"path": "/api/users", "httpMethod": "GET",
              "controllerName": "BillingUserController", "methodName": "users",
              "description": "Billing users", "serviceName": "billing"}]
            """;

    private final FakeTransport transport = new FakeTransport();
    private final DocumentSyncService documentSync = mock(DocumentSyncService.class);
    private final List<ApiEndpointMetadata> local =
            List.of(endpoint("payments", "GET", "/api/users"));

    private AggregatedEndpointRepository repository(
            AtomicReference<ApiScopeProperties> properties,
            List<ApiEndpointMetadata> localEndpoints,
            DocumentSyncService syncToUse) {
        return new AggregatedEndpointRepository(
                () -> localEndpoints, properties::get, syncToUse,
                new PeerEndpointClient(transport), new StandardEnvironment(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AtomicReference<ApiScopeProperties> billingProps() {
        return new AtomicReference<>(props(
                List.of("billing=http://billing.internal:8080"), "peer-secret"));
    }

    @Test
    void noPeersIsTransparentPassThrough() {
        var properties = new AtomicReference<>(props(List.of(), null));
        var repository = repository(properties, local, documentSync);

        assertThat(repository.getScannedEndpoints()).isSameAs(local);
        repository.refreshPeers();
        assertThat(repository.getScannedEndpoints()).isSameAs(local);
        assertThat(repository.peerStatus().configured()).isFalse();
        verify(documentSync, never()).syncAsync(anyList());
        assertThat(transport.calls.get()).isZero();
    }

    @Test
    void peersBeyondTheCapAreTruncatedNotFetched() {
        transport.respondWith(BILLING_USERS);
        var peers = new java.util.ArrayList<String>();
        for (int i = 1; i <= AggregatedEndpointRepository.MAX_PEERS + 5; i++) {
            peers.add("peer" + i + "=http://peer" + i + ".internal:8080");
        }
        var properties = new AtomicReference<>(props(peers, null));
        var repository = repository(properties, local, documentSync);
        assertThat(repository.peerStatus().peers())
                .hasSize(AggregatedEndpointRepository.MAX_PEERS);
        repository.refreshPeers();
        assertThat(repository.peerStatus().peers())
                .hasSize(AggregatedEndpointRepository.MAX_PEERS);
        assertThat(transport.calls.get())
                .isEqualTo(AggregatedEndpointRepository.MAX_PEERS);
    }

    @Test
    void sameMethodAndPathFromTwoServicesAreBothKept() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, documentSync);

        // Before the first fetch the peer is pending, local still serves.
        assertThat(repository.peerStatus().peers().get(0).state())
                .isEqualTo("pending");
        assertThat(repository.getScannedEndpoints()).hasSize(1);

        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments", "billing");
        var peer = repository.peerStatus().peers().get(0);
        assertThat(peer.label()).isEqualTo("billing");
        assertThat(peer.state()).isEqualTo("reachable");
        assertThat(peer.endpointCount()).isEqualTo(1);
        assertThat(peer.lastFetchedAt()).isEqualTo(NOW);
        assertThat(repository.peerStatus().totalEndpoints()).isEqualTo(1);
        verify(documentSync, times(1)).syncAsync(anyList());
    }

    @Test
    void peerDownAfterSuccessKeepsLastKnownEndpointsAsStale() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, documentSync);
        repository.refreshPeers();

        transport.failWith("The peer could not be reached.");
        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints()).hasSize(2);
        var peer = repository.peerStatus().peers().get(0);
        assertThat(peer.state()).isEqualTo("stale");
        assertThat(peer.endpointCount()).isEqualTo(1);
        assertThat(peer.lastFetchedAt()).isEqualTo(NOW);
    }

    @Test
    void peerNeverReachableContributesNothingButLocalServes() {
        transport.failWith("The peer could not be reached.");
        var repository = repository(billingProps(), local, documentSync);

        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments");
        var peer = repository.peerStatus().peers().get(0);
        assertThat(peer.state()).isEqualTo("unreachable");
        assertThat(peer.endpointCount()).isZero();
        assertThat(peer.lastFetchedAt()).isNull();
        // Aggregated (local) set is still synced once: document sync
        // skipped its local-only startup push because peers exist.
        verify(documentSync, times(1)).syncAsync(anyList());
    }

    @Test
    void peerRemovedFromConfigDropsItsEndpointsOnRefresh() {
        transport.respondWith(BILLING_USERS);
        var properties = billingProps();
        var repository = repository(properties, local, documentSync);
        repository.refreshPeers();
        assertThat(repository.getScannedEndpoints()).hasSize(2);

        properties.set(props(List.of(), null));
        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments");
        assertThat(repository.peerStatus().configured()).isFalse();
        // Sync ran again with the smaller set, replacing the AI
        // service's documents without the removed peer.
        verify(documentSync, times(2)).syncAsync(anyList());
    }

    @Test
    void refreshPeerEndpointsFetchesWithoutSyncing() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, documentSync);

        List<ApiEndpointMetadata> aggregated = repository.refreshPeerEndpoints();

        assertThat(aggregated).hasSize(2);
        verify(documentSync, never()).syncAsync(anyList());
    }

    @Test
    void unchangedRefreshDoesNotSyncAgain() {
        // Document sync itself retries a down AI service with backoff,
        // so aggregation only queues a new set when something changed.
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, documentSync);

        repository.refreshPeers();
        repository.refreshPeers();

        verify(documentSync, times(1)).syncAsync(anyList());
    }

    @Test
    void localEmptyButPeerPresentStillSyncsPeerEndpoints() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), List.of(), documentSync);

        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("billing");
        verify(documentSync, times(1)).syncAsync(anyList());
    }

    @Test
    void peerClaimingLocalServiceNameIsKeptSeparateFromLocal() {
        transport.respondWith("""
                [{"path": "/api/users", "httpMethod": "GET",
                  "controllerName": "UserController", "methodName": "handleUsers",
                  "description": "List users", "serviceName": "payments"}]
                """);
        var repository = repository(billingProps(), local, documentSync);

        repository.refreshPeers();

        // The payload claims serviceName "payments" (the local service),
        // but identity comes from the configured label: the peer endpoint
        // stays a separate "billing" entry instead of impersonating /
        // deduplicating against the local one.
        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments", "billing");
    }

    @Test
    void removalSyncsSmallerSetWithoutPeerDocuments() {
        transport.respondWith(BILLING_USERS);
        var properties = billingProps();
        var repository = repository(properties, local, documentSync);

        repository.refreshPeers();
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<ApiEndpointMetadata>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(documentSync, times(1)).syncAsync(captor.capture());
        assertThat(captor.getValue())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments", "billing");

        properties.set(props(List.of(), null));
        repository.refreshPeers();

        verify(documentSync, times(2)).syncAsync(captor.capture());
        assertThat(captor.getValue())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments");
    }
}
