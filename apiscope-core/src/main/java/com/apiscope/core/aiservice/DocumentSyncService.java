package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.peers.PeerConfigParser;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiScanCompletedEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Pushes scanned endpoint documents to the AI service
 * ({@code POST /internal/v1/documents/sync}) and keeps pushing until
 * the service accepts them.
 *
 * <p>Sync is always asynchronous and never blocks host startup or a
 * request thread: when the AI service is down, the latest document set
 * is retried in the background with exponential backoff
 * ({@code apiscope.ai-service.sync-retry-*}), so the service coming
 * back is picked up without a Java restart. An unchanged document set
 * (same fingerprint as the last accepted sync) is not re-sent. With
 * {@code apiscope.ai-service.enabled=false} nothing is sent at all.</p>
 *
 * <p>With peer services configured, the aggregated repository owns
 * syncing (local + peer endpoints); the local-only startup sync is
 * skipped so peer documents are never wiped by a local-only set.</p>
 *
 * <p>Recovery: if the AI service restarts with an empty index (fresh
 * container, wiped vector store), the last synced set is re-sent by a
 * periodic reconciliation check (every
 * {@code sync-retry-max-delay-seconds}) — no Java restart and no
 * manual reindex needed. One AI service serves one document set:
 * point each aggregating app at its own AI service.</p>
 */
@Component
public class DocumentSyncService {

    private static final Logger log =
            LoggerFactory.getLogger(DocumentSyncService.class);

    private final AiServiceClient client;
    private final ApiScopeProperties properties;
    private final ScheduledExecutorService executor;

    private final Object lock = new Object();
    /** Latest document set not yet accepted by the AI service. */
    private List<EndpointDocuments.Document> pendingDocuments;
    private String pendingFingerprint;
    /** Fingerprint of the last set the AI service accepted. */
    private String syncedFingerprint;
    /** Last set handed to syncAsync/reindex, for reconciliation. */
    private List<EndpointDocuments.Document> lastDocuments;
    private String lastFingerprint;
    private int attempt;
    /** Monotonic set generation; only the newest set may be written. */
    private long generation;
    private long pendingGeneration;
    /**
     * Single writer: background sync and manual reindex never write
     * to the AI service concurrently, so an older set cannot land
     * after a newer one.
     */
    private final ReentrantLock writeLock = new ReentrantLock();
    private ScheduledFuture<?> scheduled;
    private ScheduledFuture<?> reconcileScheduled;

    @Autowired
    public DocumentSyncService(AiServiceClient client,
                               ApiScopeProperties properties) {
        this(client, properties, Executors.newSingleThreadScheduledExecutor(
                runnable -> {
                    Thread thread = new Thread(runnable,
                            "apiscope-ai-document-sync");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    DocumentSyncService(AiServiceClient client, ApiScopeProperties properties,
                        ScheduledExecutorService executor) {
        this.client = client;
        this.properties = properties;
        this.executor = executor;
    }

    @EventListener
    public void onScanCompleted(ApiScanCompletedEvent event) {
        if (!PeerConfigParser.parse(properties.effectivePeers()).isEmpty()) {
            log.info("[APIScope] Peer services configured — aggregated "
                    + "document sync will run after the first peer fetch.");
            return;
        }
        syncAsync(event.endpoints());
    }

    /**
     * Queues the endpoint documents for sync and returns immediately.
     * A newer set replaces a pending older one; failures retry with
     * backoff in the background.
     */
    public void syncAsync(List<ApiEndpointMetadata> endpoints) {
        if (!client.enabled()) return;
        List<EndpointDocuments.Document> documents =
                EndpointDocuments.toDocuments(
                        endpoints == null ? List.of() : endpoints);
        if (documents.isEmpty()) {
            // A background sync must never wipe the index: an empty
            // scan (startup race, scan failure, peers not fetched
            // yet) is not evidence that every endpoint vanished.
            // Clearing is explicit via clearDocuments() from a manual
            // reindex only.
            log.warn("[APIScope] No endpoints to sync; the existing AI "
                    + "index was left as is.");
            return;
        }
        queueSync(documents);
    }

    /**
     * Explicitly clears the AI index (manual reindex when the
     * aggregated set is genuinely empty). This is the only path that
     * syncs an empty set.
     */
    public void clearDocuments() {
        if (!client.enabled()) return;
        queueSync(List.of());
    }

    private void queueSync(List<EndpointDocuments.Document> documents) {
        String fingerprint = EndpointDocuments.fingerprint(documents);
        synchronized (lock) {
            lastDocuments = documents;
            lastFingerprint = fingerprint;
            scheduleReconcileLocked();
            generation++;
            if (fingerprint.equals(syncedFingerprint)
                    && pendingDocuments == null) {
                return;
            }
            boolean replacing = pendingDocuments != null
                    && !fingerprint.equals(pendingFingerprint);
            pendingDocuments = documents;
            pendingFingerprint = fingerprint;
            pendingGeneration = generation;
            if (replacing) attempt = 0;
            scheduleAttemptLocked();
        }
    }

    private void scheduleAttemptLocked() {
        scheduleAttemptLocked(false);
    }

    /**
     * Schedules an attempt (lock held). {@code force} queues a fresh
     * attempt even while the current one is running — the executor
     * is single-threaded, so it runs right after; without it a set
     * that arrived mid-attempt would never be tried.
     */
    private void scheduleAttemptLocked(boolean force) {
        if (force || scheduled == null || scheduled.isDone()) {
            try {
                scheduled = executor.schedule(this::attemptSync, 0,
                        TimeUnit.SECONDS);
            } catch (java.util.concurrent.RejectedExecutionException ex) {
                // Shutting down; nothing to sync into.
                scheduled = null;
            }
        }
    }

    /**
     * Manual reindex: pushes the current documents now with
     * {@code force}, so the AI service re-embeds all of them in one
     * indexing job. Synchronous so the caller learns the
     * outcome: {@link AiServiceException} (503 when the service is
     * down/disabled, otherwise the service's own error) on failure.
     * Refuses an empty endpoint set instead of wiping the index when a
     * scan found nothing.
     */
    public void reindex(List<ApiEndpointMetadata> endpoints) {
        if (endpoints == null || endpoints.isEmpty()) {
            throw new AiServiceException(409, "no-endpoints",
                    "No endpoints were scanned, so there is nothing to "
                            + "reindex. The existing index was left as is.");
        }
        List<EndpointDocuments.Document> documents =
                EndpointDocuments.toDocuments(endpoints);
        String fingerprint = EndpointDocuments.fingerprint(documents);
        long reindexGeneration;
        synchronized (lock) {
            // Supersedes any queued background set: when that attempt
            // runs it will see its generation is stale and skip,
            // instead of overwriting this newer reindex.
            reindexGeneration = ++generation;
        }
        writeLock.lock();
        try {
            client.syncDocuments(documents, fingerprint, true);
        } finally {
            writeLock.unlock();
        }
        synchronized (lock) {
            lastDocuments = documents;
            lastFingerprint = fingerprint;
            scheduleReconcileLocked();
            syncedFingerprint = fingerprint;
            if (pendingGeneration < reindexGeneration
                    || fingerprint.equals(pendingFingerprint)) {
                pendingDocuments = null;
                pendingFingerprint = null;
                attempt = 0;
            }
        }
        log.info("[APIScope] Reindex requested: {} endpoint documents "
                + "synced to the AI service for forced re-embedding.",
                documents.size());
    }

    /** True while a document set is still waiting to be accepted. */
    public boolean syncPending() {
        synchronized (lock) {
            return pendingDocuments != null;
        }
    }

    private void attemptSync() {
        List<EndpointDocuments.Document> documents;
        String fingerprint;
        long attemptGeneration;
        synchronized (lock) {
            documents = pendingDocuments;
            fingerprint = pendingFingerprint;
            attemptGeneration = pendingGeneration;
            if (documents == null) return;
            attempt++;
        }
        writeLock.lock();
        try {
            synchronized (lock) {
                if (attemptGeneration != generation
                        || !fingerprint.equals(pendingFingerprint)) {
                    // Superseded by a newer sync/reindex while queued
                    // or waiting for the writer lock: writing this
                    // stale set now would roll the index backwards.
                    if (pendingGeneration < generation) {
                        pendingDocuments = null;
                        pendingFingerprint = null;
                        attempt = 0;
                    } else if (pendingDocuments != null) {
                        scheduleAttemptLocked(true);
                    }
                    return;
                }
            }
            client.syncDocuments(documents, fingerprint, false, false);
        } catch (AiServiceException ex) {
            onSyncFailure(ex, fingerprint);
            return;
        } catch (RuntimeException ex) {
            onSyncFailure(AiServiceException.unavailable(ex), fingerprint);
            return;
        } finally {
            writeLock.unlock();
        }
        synchronized (lock) {
            syncedFingerprint = fingerprint;
            if (fingerprint.equals(pendingFingerprint)
                    && attemptGeneration == pendingGeneration) {
                pendingDocuments = null;
                pendingFingerprint = null;
                attempt = 0;
            } else if (pendingDocuments != null) {
                // A newer set arrived while this one was in flight.
                scheduleAttemptLocked(true);
            }
        }
        log.info("[APIScope] Synced {} endpoint documents to the AI "
                + "service.", documents.size());
    }

    private void onSyncFailure(AiServiceException ex, String fingerprint) {
        var settings = properties.aiService();
        synchronized (lock) {
            if (!fingerprint.equals(pendingFingerprint)) {
                // Superseded by a newer set; try that one promptly.
                if (pendingDocuments != null) {
                    scheduleAttemptLocked(true);
                }
                return;
            }
            if (!client.enabled()) {
                pendingDocuments = null;
                pendingFingerprint = null;
                attempt = 0;
                return;
            }
            if (isNonRetryable(ex)) {
                // The service understood and rejected this exact set
                // (bad/oversized documents, wrong token): retrying
                // the identical request cannot succeed. Drop it; the
                // next scan/reindex queues a fresh set.
                log.warn("[APIScope] The AI service rejected the "
                        + "endpoint documents ({}), so they will not be "
                        + "retried. Fix the cause, then reindex. The "
                        + "rest of APIScope works normally.", ex.kind());
                pendingDocuments = null;
                pendingFingerprint = null;
                attempt = 0;
                return;
            }
            if (settings.syncRetryMaxAttempts() > 0
                    && attempt >= settings.syncRetryMaxAttempts()) {
                log.warn("[APIScope] Could not sync endpoint documents to "
                        + "the AI service after {} attempt(s) ({}). AI "
                        + "features stay unavailable until a reindex "
                        + "succeeds; the rest of APIScope works normally.",
                        attempt, ex.kind());
                pendingDocuments = null;
                pendingFingerprint = null;
                attempt = 0;
                return;
            }
            long delaySeconds = retryDelaySeconds(attempt, settings);
            log.info("[APIScope] AI service not reachable for document "
                    + "sync ({}); retrying in {}s. Explorer, API Testing, "
                    + "Flow and graphs still work.", ex.kind(), delaySeconds);
            try {
                scheduled = executor.schedule(this::attemptSync,
                        delaySeconds, TimeUnit.SECONDS);
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                scheduled = null;
            }
        }
    }

    /** Starts the periodic reconciliation check once (lock held). */
    private void scheduleReconcileLocked() {
        if (reconcileScheduled != null && !reconcileScheduled.isDone()) {
            return;
        }
        long interval = Math.max(1,
                properties.aiService().syncRetryMaxDelaySeconds());
        reconcileScheduled = executor.scheduleWithFixedDelay(
                this::reconcile, interval, interval, TimeUnit.SECONDS);
    }

    /**
     * If the AI service answers but holds fewer retained documents
     * than the last set Java synced (it restarted empty), re-send that
     * set. A down service is left to the retry backoff; a failed index
     * that still retains the documents is left to the UI reindex
     * affordance, so this never loops re-embedding.
     */
    private void reconcile() {
        List<EndpointDocuments.Document> documents;
        String fingerprint;
        synchronized (lock) {
            if (pendingDocuments != null || lastDocuments == null
                    || lastDocuments.isEmpty() || !client.enabled()) {
                return;
            }
            documents = lastDocuments;
            fingerprint = lastFingerprint;
        }
        client.invalidateIndexCache();
        AiServiceClient.IndexSnapshot snapshot = client.indexSnapshot();
        if (!snapshot.reachable() || snapshot.index() == null) return;
        var index = snapshot.index();
        int retained = index.has("retainedDocumentCount")
                ? index.path("retainedDocumentCount").asInt(0)
                : index.path("documentCount").asInt(0);
        if (retained >= documents.size()) return;
        synchronized (lock) {
            if (pendingDocuments != null
                    || !fingerprint.equals(lastFingerprint)) {
                return;
            }
            log.info("[APIScope] AI service index holds {} of {} synced "
                    + "documents (it may have restarted empty) — "
                    + "re-syncing endpoint documents.", retained,
                    documents.size());
            pendingDocuments = documents;
            pendingFingerprint = fingerprint;
            pendingGeneration = ++generation;
            syncedFingerprint = null;
            attempt = 0;
            scheduleAttemptLocked();
        }
    }

    /**
     * A 4xx answer (except 408 timeout / 429 rate-limited) means the
     * request itself is wrong; only 5xx/unavailable/timeout retry.
     */
    static boolean isNonRetryable(AiServiceException ex) {
        int status = ex.status();
        return status >= 400 && status < 500
                && status != 408 && status != 429;
    }

    /** Exponential backoff: initial delay doubling up to the cap. */
    static long retryDelaySeconds(int attempt,
                                  ApiScopeProperties.AiService settings) {
        long delay = settings.syncRetryInitialDelaySeconds();
        for (int i = 1; i < attempt && delay < settings.syncRetryMaxDelaySeconds();
                i++) {
            delay = Math.min(settings.syncRetryMaxDelaySeconds(), delay * 2);
        }
        return Math.min(delay, settings.syncRetryMaxDelaySeconds());
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
