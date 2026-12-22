package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.aiservice.DocumentSyncService;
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
 * Multi-service aggregated endpoint set: wraps the local scanner and
 * merges in endpoints fetched from operator-configured peer APIScope
 * services, so Explorer, chat, mock data and status see every service.
 * Registered {@code @Primary} so existing {@link EndpointRepository}
 * consumers get the aggregated view without wiring changes.
 *
 * <p>With no effective peers this is a transparent pass-through to the
 * local scanner (same list reference, no executor, no sync) — zero
 * behaviour change. With peers, the first fetch runs asynchronously
 * after the local scan so a down or slow peer never blocks boot, then
 * refreshes periodically ({@code apiscope.index.peer-refresh-seconds},
 * 0 disables). The aggregated endpoint documents are pushed to the AI
 * service through {@link DocumentSyncService} (which retries with
 * backoff when it is down); no vectors are ever imported. A peer that
 * goes down keeps its last-known endpoints ({@code stale}); a peer
 * removed from the configuration drops out on the next refresh and
 * the next document sync replaces the AI service's set without it.</p>
 */
@Component
@Primary
public class AggregatedEndpointRepository implements EndpointRepository {

    private static final Logger log =
            LoggerFactory.getLogger(AggregatedEndpointRepository.class);

    /**
     * Max peers aggregated, aligned with the tracing peer collector's
     * cap: configuration beyond this is ignored (plain warning,
     * truncated in configuration order), never fetched.
     */
    static final int MAX_PEERS = 20;

    private final EndpointRepository localRepository;
    private final Supplier<ApiScopeProperties> properties;
    private final DocumentSyncService documentSync;
    private final PeerEndpointClient client;
    private final Environment environment;
    private final Clock clock;
    private final PeerStateTracker tracker = new PeerStateTracker();
    private final Object refreshLock = new Object();
    private final PeerRefreshScheduler scheduler = new PeerRefreshScheduler();

    private volatile boolean syncDirty;
    /** Peer count last warned about, so the cap warning is not repeated. */
    private final java.util.concurrent.atomic.AtomicInteger
            lastPeerCapWarnedCount =
            new java.util.concurrent.atomic.AtomicInteger(-1);
    private List<ApiEndpointMetadata> cachedAggregated;
    private List<ApiEndpointMetadata> cachedLocal;
    private long cachedPeerVersion = -1;

    @Autowired
    public AggregatedEndpointRepository(
            @Qualifier("apiMetadataScanner") EndpointRepository localRepository,
            ApiScopeProperties properties,
            DocumentSyncService documentSync,
            Environment environment) {
        this(localRepository, () -> properties, documentSync,
                new PeerEndpointClient(new HttpPeerTransport(properties)),
                environment, Clock.systemUTC());
    }

    AggregatedEndpointRepository(EndpointRepository localRepository,
                                 Supplier<ApiScopeProperties> properties,
                                 DocumentSyncService documentSync,
                                 PeerEndpointClient client,
                                 Environment environment,
                                 Clock clock) {
        this.localRepository = localRepository;
        this.properties = properties;
        this.documentSync = documentSync;
        this.client = client;
        this.environment = environment;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        List<PeerConfig> configs = configuredPeers();
        tracker.reconcile(configs);
        // Document sync skips its local-only startup push when peers are
        // configured, so the first refresh must sync the aggregated set
        // even when every peer is down.
        this.syncDirty = !properties.get().effectivePeers().isEmpty();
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
     * Fetches every peer now, updates last-known state, and re-syncs the
     * aggregated documents to the AI service when the set changed.
     * Never throws: peer failures are logged in plain English and local
     * endpoints keep serving. Safe to call from an admin reindex.
     */
    public void refreshPeers() {
        synchronized (refreshLock) {
            refresh(true);
        }
    }

    /**
     * Fetches every peer now and returns the aggregated endpoints without
     * syncing, for callers that run their own reindex next.
     * Never throws for peer failures.
     */
    public List<ApiEndpointMetadata> refreshPeerEndpoints() {
        synchronized (refreshLock) {
            return refresh(false);
        }
    }

    private List<ApiEndpointMetadata> refresh(boolean sync) {
        ApiScopeProperties props = properties.get();
        List<PeerConfig> configs = cappedPeers(props);
        if (configs.isEmpty() && tracker.isEmpty() && !syncDirty) {
            return getScannedEndpoints();
        }
        List<ApiEndpointMetadata> before = getScannedEndpoints();
        boolean configChanged = tracker.reconcile(configs);
        if (configChanged) syncDirty = true;
        fetchAllPeers(props, configs);
        List<ApiEndpointMetadata> aggregated = getScannedEndpoints();
        if (sync && (syncDirty || !aggregated.equals(before))) {
            syncAggregated(aggregated);
        } else if (!aggregated.equals(before)) {
            syncDirty = true;
        }
        return aggregated;
    }


    /**
     * Fetches peers in parallel under one overall deadline
     * ({@code apiscope.index.peer-fetch-deadline-seconds}, defaulting
     * to the per-peer timeout): N slow peers cost one timeout, not N.
     * Results are recorded in configuration order; a peer that misses
     * the deadline keeps its last-known endpoints like any failure.
     */
    private void fetchAllPeers(ApiScopeProperties props,
                               List<PeerConfig> configs) {
        if (configs.isEmpty()) return;
        Duration perPeer = Duration.ofSeconds(
                props.index().peerTimeoutSeconds());
        Duration deadline = Duration.ofSeconds(
                props.index().effectivePeerFetchDeadlineSeconds());
        Duration fetchTimeout = perPeer.compareTo(deadline) < 0
                ? perPeer : deadline;
        int maxBytes = props.index().peerMaxResponseKb() * 1024;
        String peerToken = props.effectivePeerToken();
        long deadlineNanos = System.nanoTime() + deadline.toNanos();
        var futures = new java.util.ArrayList<
                java.util.concurrent.Future<PeerEndpointClient.FetchResult>>();
        var executor = java.util.concurrent.Executors
                .newVirtualThreadPerTaskExecutor();
        try {
            for (PeerConfig peer : configs) {
                futures.add(executor.submit(() -> client.fetch(peer,
                        peerToken, fetchTimeout, maxBytes)));
            }
            for (int i = 0; i < configs.size(); i++) {
                PeerConfig peer = configs.get(i);
                var future = futures.get(i);
                try {
                    long remainingMs = Math.max(0, java.util.concurrent
                            .TimeUnit.NANOSECONDS.toMillis(
                                    deadlineNanos - System.nanoTime()));
                    PeerEndpointClient.FetchResult result =
                            future.get(remainingMs,
                                    java.util.concurrent.TimeUnit.MILLISECONDS);
                    tracker.recordSuccess(peer, result.endpoints(),
                            Instant.now(clock), result.truncated());
                    log.info("[APIScope] Peer {}: {} endpoints{}.",
                            peer.displayLabel(),
                            result.endpoints().size(),
                            result.truncated()
                                    ? " (truncated by APIScope safety "
                                            + "caps; see status)"
                                    : "");
                    if (result.truncated()) {
                        log.warn("[APIScope] Peer {} returned more "
                                + "endpoint data than APIScope accepts; "
                                + "the excess was truncated.",
                                peer.displayLabel());
                    }
                } catch (java.util.concurrent.TimeoutException ex) {
                    future.cancel(true);
                    tracker.recordFailure(peer);
                    log.warn("[APIScope] Peer {} did not answer within "
                            + "the peer fetch deadline. Last-known "
                            + "endpoints are kept if any.",
                            peer.displayLabel());
                } catch (java.util.concurrent.ExecutionException ex) {
                    tracker.recordFailure(peer);
                    Throwable cause = ex.getCause();
                    if (cause instanceof PeerFetchException fetchEx) {
                        log.warn("[APIScope] Peer {} could not be "
                                        + "refreshed: {} Last-known "
                                        + "endpoints are kept if any.",
                                peer.displayLabel(),
                                fetchEx.getMessage());
                    } else {
                        log.warn("[APIScope] Peer {} could not be "
                                        + "refreshed ({}). Last-known "
                                        + "endpoints are kept if any.",
                                peer.displayLabel(),
                                cause == null ? "unknown"
                                        : cause.getClass().getSimpleName());
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    futures.forEach(f -> f.cancel(true));
                    tracker.recordFailure(peer);
                    log.warn("[APIScope] Peer refresh was interrupted; "
                            + "last-known endpoints are kept.");
                    return;
                }
            }
        } finally {
            // Not close(): a fetch ignoring interrupts must not hold
            // the refresh past its deadline. Its own transport
            // timeout is capped to the deadline as a backstop.
            executor.shutdownNow();
        }
    }

    private void syncAggregated(List<ApiEndpointMetadata> aggregated) {
        if (documentSync == null) {
            syncDirty = false;
            return;
        }
        // Async and self-retrying: a down AI service never blocks peer
        // refresh, and the pending set is pushed when it recovers.
        documentSync.syncAsync(aggregated);
        syncDirty = false;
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
        return cappedPeers(properties.get());
    }

    /** Parsed peers truncated to {@link #MAX_PEERS}, with one warning. */
    private List<PeerConfig> cappedPeers(ApiScopeProperties props) {
        List<PeerConfig> configs =
                PeerConfigParser.parse(props.effectivePeers());
        if (configs.size() <= MAX_PEERS) return configs;
        if (lastPeerCapWarnedCount.getAndSet(configs.size())
                != configs.size()) {
            log.warn("[APIScope] {} peers are configured, more than the "
                    + "maximum of {} APIScope aggregates; ignoring the "
                    + "entries beyond the first {}. Remove the extra "
                    + "apiscope.peers entries to silence this warning.",
                    configs.size(), MAX_PEERS, MAX_PEERS);
        }
        return List.copyOf(configs.subList(0, MAX_PEERS));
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
