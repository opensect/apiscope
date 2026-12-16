package com.apiscope.core.ingestor;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Records ingestion outcomes for the status endpoint, separate from the
 * ingestion mechanics in {@link ApiDocumentIngestor}: what was ingested,
 * when it was last actually embedded, and the plain-English summary of the
 * last failure/outcome (never raw exception messages, which can contain
 * paths/URLs).
 *
 * <p>All mutations and snapshots are guarded by one lock that is never held
 * during embedding, so status polls are cheap and consistent.</p>
 */
final class IngestStatusTracker {

    /** Set only after a successful ingest (or a verified up-to-date store). */
    private final AtomicBoolean ingested = new AtomicBoolean(false);
    private volatile Set<String> ingestedIds = Set.of();
    private volatile String ingestedFingerprint;
    private volatile String lastError;
    private volatile Instant lastIndexedAt;
    private volatile boolean lastAttemptFailed;

    boolean ingested() {
        return ingested.get();
    }

    Set<String> ingestedIds() {
        return ingestedIds;
    }

    String ingestedFingerprint() {
        return ingestedFingerprint;
    }

    ApiDocumentIngestor.IngestStatus snapshot(boolean inProgress) {
        synchronized (this) {
            return new ApiDocumentIngestor.IngestStatus(inProgress, ingested.get(),
                    ingestedIds.size(), lastError, lastIndexedAt, lastAttemptFailed);
        }
    }

    /**
     * Successful ingest (or verified up-to-date index); clears any previous
     * error. {@code actuallyIndexed} is false when the existing index was
     * only verified, so {@code lastIndexedAt} is not overstated.
     */
    synchronized void recordSuccess(Set<String> documentIds, String fingerprint,
                                    boolean actuallyIndexed) {
        ingestedIds = Set.copyOf(documentIds);
        ingestedFingerprint = fingerprint;
        if (actuallyIndexed) lastIndexedAt = Instant.now();
        lastError = null;
        lastAttemptFailed = false;
        ingested.set(true);
    }

    /** Failed attempt; any previously ingested index keeps serving. */
    synchronized void recordFailure(String summary) {
        lastError = summary;
        lastAttemptFailed = true;
    }

    /**
     * Non-failure outcome (no vector store / no endpoints) explaining an
     * unavailable/empty index without marking the attempt as failed.
     */
    synchronized void recordOutcome(String summary) {
        lastError = summary;
        lastAttemptFailed = false;
    }
}
