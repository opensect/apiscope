package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiScanCompletedEvent;
import com.apiscope.core.scanner.EndpointRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * Multi-service aggregated index: wraps the local scanner and merges in
 * endpoints fetched from operator-configured peer APIScope services, so
 * Explorer, chat retrieval, mock data and status see every service.
 * Registered {@code @Primary} so existing {@link EndpointRepository}
 * consumers get the aggregated view without wiring changes.
 *
 * <p>With no effective peers this is a transparent pass-through to the
 * local scanner (same list reference, no executor, no ingest) — zero
 * behaviour change. With peers, the first fetch runs asynchronously
 * after the local scan so a down or slow peer never blocks boot, then
 * refreshes periodically ({@code apiscope.index.peer-refresh-seconds},
 * 0 disables). Peer endpoints are embedded locally through the existing
 * ingestor; vectors are never imported. A peer that goes down keeps its
 * last-known endpoints ({@code stale}); a peer removed from the
 * configuration drops out on the next refresh and its documents are
 * deleted by the ingestor's stale-document cleanup.</p>
 */
@Component
@Primary
public class AggregatedEndpointRepository implements EndpointRepository {

    private static final Logger log =
            LoggerFactory.getLogger(AggregatedEndpointRepository.class);

    private final EndpointRepository localRepository;
    private final Supplier<ApiScopeProperties> properties;
    private final ApiDocumentIngestor ingestor;
    private final PeerEndpointClient client;
    private final Environment environment;
    private final Clock clock;
    private final PeerStateTracker tracker = new PeerStateTracker();
    private final Object refreshLock = new Object();
    private final PeerRefreshScheduler scheduler = new PeerRefreshScheduler();

    private volatile boolean ingestDirty;
    private List<ApiEndpointMetadata> cachedAggregated;
    private List<ApiEndpointMetadata> cachedLocal;
    private long cachedPeerVersion = -1;

    @Autowired
    public AggregatedEndpointRepository(
            @Qualifier("apiMetadataScanner") EndpointRepository localRepository,
            ApiScopeProperties properties,
            ApiDocumentIngestor ingestor,
            Environment environment) {
        this(localRepository, () -> properties, ingestor,
                new PeerEndpointClient(new HttpPeerTransport()),
                environment, Clock.systemUTC());
    }

    AggregatedEndpointRepository(EndpointRepository localRepository,
                                 Supplier<ApiScopeProperties> properties,
                                 ApiDocumentIngestor ingestor,
                                 PeerEndpointClient client,
                                 Environment environment,
                                 Clock clock) {
        this.localRepository = localRepository;
        this.properties = properties;
        this.ingestor = ingestor;
        this.client = client;
        this.environment = environment;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        List<PeerConfig> configs = configuredPeers();
        tracker.reconcile(configs);
        // The ingestor skips its local-only startup ingest when peers are
        // configured, so the first refresh must ingest the aggregated set
        // even when every peer is down.
        this.ingestDirty = !properties.get().effectivePeers().isEmpty();
    }

    @Override
    public synchronized List<ApiEndpointMetadata> getScannedEndpoints() {
        List<ApiEndpointMetadata> local = localEndpoints();
        if (tracker.isEmpty()) return local;
        long peerVersion = tracker.version();
        if (cachedAggregated != null && cachedLocal == local
                && cachedPeerVersion == peerVersion) {
            return cachedAggregated;
        }
        cachedAggregated = EndpointMerger.merge(local, tracker.peerEndpoints());
        cachedLocal = local;
        cachedPeerVersion = peerVersion;
        return cachedAggregated;
    }

    @Override
    public boolean scanCompleted() {
        return localRepository == null || localRepository.scanCompleted();
    }

    /** This application's service name: scanned, configured, else "local". */
    public String localServiceName() {
        for (ApiEndpointMetadata endpoint : localEndpoints()) {
            if (endpoint.serviceName() != null
                    && !endpoint.serviceName().isBlank()) {
                return endpoint.serviceName().trim();
            }
        }
        String configured = environment == null ? null
                : environment.getProperty("spring.application.name");
        if (configured != null && !configured.isBlank()) return configured.trim();
        String tracing = properties.get().tracing().serviceName();
        return tracing == null || tracing.isBlank()
                ? ServiceNames.LOCAL : tracing.trim();
    }

    /** Peer snapshot for status; never contains URLs, hosts or the token. */
    public PeerAggregationStatus peerStatus() {
        return tracker.snapshot();
    }

    /**
     * After the local scan: first peer fetch asynchronously (never blocks
     * boot), then periodic refresh when enabled. No-op without peers.
     */
    @EventListener
    public void onScanCompleted(ApiScanCompletedEvent event) {
        if (properties.get().effectivePeers().isEmpty()) return;
        scheduler.start(this::refreshPeersQuietly,
                properties.get().index().peerRefreshSeconds());
    }

    /**
     * Fetches every peer now, updates last-known state, and re-ingests the
     * aggregated set (non-forced) when it changed or a previous ingest
     * failed. Never throws: peer or embedding failures are logged in
     * plain English and local endpoints keep serving. Safe to call from
     * an admin reindex before a forced reindex.
     */
    public void refreshPeers() {
        synchronized (refreshLock) {
            refresh(true);
        }
    }

    /**
     * Fetches every peer now and returns the aggregated endpoints without
     * ingesting, for callers that run their own (forced) reindex next.
     * Never throws for peer failures.
     */
    public List<ApiEndpointMetadata> refreshPeerEndpoints() {
        synchronized (refreshLock) {
            return refresh(false);
        }
    }

    private List<ApiEndpointMetadata> refresh(boolean ingest) {
        ApiScopeProperties props = properties.get();
        List<PeerConfig> configs = PeerConfigParser.parse(props.effectivePeers());
        if (configs.isEmpty() && tracker.isEmpty() && !ingestDirty) {
            return getScannedEndpoints();
        }
        List<ApiEndpointMetadata> before = getScannedEndpoints();
        boolean configChanged = tracker.reconcile(configs);
        if (configChanged) ingestDirty = true;
        Duration timeout = Duration.ofSeconds(props.index().peerTimeoutSeconds());
        int maxBytes = props.index().peerMaxResponseKb() * 1024;
        for (PeerConfig peer : configs) {
            try {
                List<ApiEndpointMetadata> endpoints = client.fetchEndpoints(
                        peer, props.effectivePeerToken(), timeout, maxBytes);
                tracker.recordSuccess(peer, endpoints, Instant.now(clock));
                log.info("[APIScope] Peer {}: {} endpoints.",
                        peer.displayLabel(), endpoints.size());
            } catch (PeerFetchException ex) {
                tracker.recordFailure(peer);
                log.warn("[APIScope] Peer {} could not be refreshed: {} "
                        + "Last-known endpoints are kept if any.",
                        peer.displayLabel(), ex.getMessage());
            } catch (RuntimeException ex) {
                tracker.recordFailure(peer);
                log.warn("[APIScope] Peer {} could not be refreshed ({}). "
                        + "Last-known endpoints are kept if any.",
                        peer.displayLabel(), ex.getClass().getSimpleName());
            }
        }
        List<ApiEndpointMetadata> aggregated = getScannedEndpoints();
        if (ingest && (ingestDirty || !aggregated.equals(before))) {
            ingestAggregated(aggregated);
        } else if (!aggregated.equals(before)) {
            ingestDirty = true;
        }
        return aggregated;
    }

    private void ingestAggregated(List<ApiEndpointMetadata> aggregated) {
        if (ingestor == null) {
            ingestDirty = false;
            return;
        }
        try {
            ingestor.refreshIngest(aggregated);
            ingestDirty = false;
        } catch (RuntimeException ex) {
            // Keep the dirty flag: the next refresh retries the ingest
            // even when the endpoint set itself has not changed again.
            ingestDirty = true;
            log.warn("[APIScope] Aggregated index update failed ({}). "
                    + "It will be retried on the next peer refresh.",
                    ex.getClass().getSimpleName());
        }
    }

    private void refreshPeersQuietly() {
        try {
            refreshPeers();
        } catch (RuntimeException ex) {
            log.warn("[APIScope] Peer refresh failed ({}). "
                    + "Local endpoints are still available.",
                    ex.getClass().getSimpleName());
        }
    }

    private List<PeerConfig> configuredPeers() {
        return PeerConfigParser.parse(properties.get().effectivePeers());
    }

    private List<ApiEndpointMetadata> localEndpoints() {
        List<ApiEndpointMetadata> local = localRepository.getScannedEndpoints();
        return local == null ? List.of() : local;
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdown();
    }
}
