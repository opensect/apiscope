package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.peers.PeerTestSupport.FakeTransport;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.apiscope.core.peers.PeerTestSupport.endpoint;
import static com.apiscope.core.peers.PeerTestSupport.props;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AggregatedEndpointRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-16T06:00:00Z");
    private static final String BILLING_USERS = """
            [{"path": "/api/users", "httpMethod": "GET",
              "controllerName": "BillingUserController", "methodName": "users",
              "description": "Billing users", "serviceName": "billing"}]
            """;

    private final FakeTransport transport = new FakeTransport();
    private final ApiDocumentIngestor ingestor = mock(ApiDocumentIngestor.class);
    private final List<ApiEndpointMetadata> local =
            List.of(endpoint("payments", "GET", "/api/users"));

    private AggregatedEndpointRepository repository(
            AtomicReference<ApiScopeProperties> properties,
            List<ApiEndpointMetadata> localEndpoints,
            ApiDocumentIngestor ingestorToUse) {
        return new AggregatedEndpointRepository(
                () -> localEndpoints, properties::get, ingestorToUse,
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
        var repository = repository(properties, local, ingestor);

        assertThat(repository.getScannedEndpoints()).isSameAs(local);
        repository.refreshPeers();
        assertThat(repository.getScannedEndpoints()).isSameAs(local);
        assertThat(repository.peerStatus().configured()).isFalse();
        verify(ingestor, never()).refreshIngest(anyList());
        assertThat(transport.calls).isZero();
    }

    @Test
    void sameMethodAndPathFromTwoServicesAreBothKept() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, ingestor);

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
        verify(ingestor, times(1)).refreshIngest(anyList());
    }

    @Test
    void peerDownAfterSuccessKeepsLastKnownEndpointsAsStale() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, ingestor);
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
        var repository = repository(billingProps(), local, ingestor);

        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments");
        var peer = repository.peerStatus().peers().get(0);
        assertThat(peer.state()).isEqualTo("unreachable");
        assertThat(peer.endpointCount()).isZero();
        assertThat(peer.lastFetchedAt()).isNull();
        // Aggregated (local) set is still ingested once: the ingestor
        // skipped its local-only startup ingest because peers exist.
        verify(ingestor, times(1)).refreshIngest(anyList());
    }

    @Test
    void peerRemovedFromConfigDropsItsEndpointsOnRefresh() {
        transport.respondWith(BILLING_USERS);
        var properties = billingProps();
        var repository = repository(properties, local, ingestor);
        repository.refreshPeers();
        assertThat(repository.getScannedEndpoints()).hasSize(2);

        properties.set(props(List.of(), null));
        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("payments");
        assertThat(repository.peerStatus().configured()).isFalse();
        // Ingest ran again with the smaller set so stale documents delete.
        verify(ingestor, times(2)).refreshIngest(anyList());
    }

    @Test
    void refreshPeerEndpointsFetchesWithoutIngesting() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), local, ingestor);

        List<ApiEndpointMetadata> aggregated = repository.refreshPeerEndpoints();

        assertThat(aggregated).hasSize(2);
        verify(ingestor, never()).refreshIngest(anyList());
    }

    @Test
    void failedIngestIsRetriedOnNextRefreshEvenWhenUnchanged() {
        transport.respondWith(BILLING_USERS);
        doThrow(new ApiDocumentIngestor.IngestionException("embedding down"))
                .doNothing()
                .when(ingestor).refreshIngest(anyList());
        var repository = repository(billingProps(), local, ingestor);

        repository.refreshPeers();
        repository.refreshPeers();

        verify(ingestor, times(2)).refreshIngest(anyList());
    }

    @Test
    void localEmptyButPeerPresentStillIngestsPeerEndpoints() {
        transport.respondWith(BILLING_USERS);
        var repository = repository(billingProps(), List.of(), ingestor);

        repository.refreshPeers();

        assertThat(repository.getScannedEndpoints())
                .extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("billing");
        verify(ingestor, times(1)).refreshIngest(anyList());
    }

    @Test
    void peerClaimingLocalServiceNameIsKeptSeparateFromLocal() {
        transport.respondWith("""
                [{"path": "/api/users", "httpMethod": "GET",
                  "controllerName": "UserController", "methodName": "handleUsers",
                  "description": "List users", "serviceName": "payments"}]
                """);
        var repository = repository(billingProps(), local, ingestor);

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
    void removalDeletesPeerDocumentsFromVectorStore(@TempDir Path tempDir) {
        transport.respondWith(BILLING_USERS);
        VectorStore vectorStore = mock(VectorStore.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<VectorStore> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(vectorStore);
        String storePath = tempDir.resolve("store.json").toString();
        var properties = new AtomicReference<>(props(
                List.of("billing=http://billing.internal:8080"), null,
                List.of(), null, ApiScopeProperties.Index.defaults(), storePath));
        ApiDocumentIngestor realIngestor =
                new ApiDocumentIngestor(provider, properties.get());
        var repository = repository(properties, local, realIngestor);

        repository.refreshPeers();
        List<String> addedIds = new ArrayList<>();
        verify(vectorStore, times(1)).add(anyList());
        org.mockito.ArgumentCaptor<List<Document>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        captor.getValue().forEach(doc -> addedIds.add(doc.getId()));
        assertThat(addedIds).hasSize(2);

        properties.set(props(List.of(), null, List.of(), null,
                ApiScopeProperties.Index.defaults(), storePath));
        repository.refreshPeers();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<String>> deleted =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(vectorStore).delete(deleted.capture());
        assertThat(deleted.getValue()).hasSize(1);
        assertThat(addedIds).containsAll(deleted.getValue());
    }
}
