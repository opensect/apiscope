package com.apiscope.core.ingestor;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.config.EmbeddingIdentity;
import com.apiscope.core.config.VectorStoreMarker;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.llm.RuntimeLlmConfig;
import com.apiscope.core.peers.PeerConfigParser;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiScanCompletedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Listens for {@link ApiScanCompletedEvent} and ingests discovered endpoints
 * into the {@link VectorStore} as embeddings for RAG similarity search.
 *
 * <p>Documents get deterministic IDs derived from the endpoint identity, so
 * re-ingesting replaces documents instead of duplicating them; IDs ingested
 * previously (tracked in memory and in the {@link VectorStoreMarker} sidecar
 * file) that no longer correspond to an endpoint are deleted, so stale
 * endpoints do not linger.</p>
 *
 * <p>Startup ingestion is skipped only when the marker proves the persisted
 * store already contains exactly the current endpoint set — the mere
 * existence of a store file (which may be empty or the result of a failed
 * ingest) is never treated as proof.</p>
 *
 * <p>Ingestion is single-flight: a manual reindex while another ingest is
 * running is rejected instead of interleaving with it.</p>
 *
 * <p>Every outcome is also recorded in an {@link IngestStatus} snapshot so the
 * status endpoint can report real health/failure state instead of the UI
 * guessing. Recorded error summaries are short plain-English strings chosen
 * at the failure site — never raw exception messages, which can contain file
 * paths or URLs.</p>
 *
 * <p>Uses ObjectProvider so the app starts gracefully when no VectorStore is configured.</p>
 */
@Component
public class ApiDocumentIngestor {

    private static final Logger log = LoggerFactory.getLogger(ApiDocumentIngestor.class);

    /** Thrown when a reindex is requested while another ingest is already running. */
    public static class ReindexAlreadyRunningException extends RuntimeException {
        public ReindexAlreadyRunningException(String message) {
            super(message);
        }
    }

    /** Thrown when ingestion/reindex fails; the cause carries the underlying failure. */
    public static class IngestionException extends RuntimeException {
        public IngestionException(String message) {
            super(message);
        }

        public IngestionException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Point-in-time ingestion snapshot for the status endpoint.
     * {@code lastError} is a plain-English summary (never a raw exception
     * message); {@code lastAttemptFailed} separates real failures from
     * informational outcomes (no vector store / no endpoints);
     * {@code lastIndexedAt} is set only on actual embedding in this run.
     */
    public record IngestStatus(boolean inProgress,
                               boolean ingested,
                               int indexedDocuments,
                               String lastError,
                               Instant lastIndexedAt,
                               boolean lastAttemptFailed) {}

    private final ObjectProvider<VectorStore> vectorStoreProvider;
    private final ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider;
    private final ApiScopeProperties properties;

    /** Single-flight guard: at most one ingest/reindex runs at a time. */
    private final AtomicBoolean inProgress = new AtomicBoolean(false);
    /** Ingestion outcome/status recording (separate responsibility). */
    private final IngestStatusTracker statusTracker = new IngestStatusTracker();

    @Autowired
    public ApiDocumentIngestor(ObjectProvider<VectorStore> vectorStoreProvider,
                                ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider,
                                ApiScopeProperties properties) {
        this.vectorStoreProvider   = vectorStoreProvider;
        this.runtimeConfigProvider = runtimeConfigProvider;
        this.properties            = properties;
    }

    /** Compatibility constructor without runtime LLM configuration. */
    public ApiDocumentIngestor(ObjectProvider<VectorStore> vectorStoreProvider,
                                ApiScopeProperties properties) {
        this(vectorStoreProvider, null, properties);
    }

    private RuntimeLlmConfig runtimeConfig() {
        return runtimeConfigProvider == null
                ? null : runtimeConfigProvider.getIfAvailable();
    }

    /** Embedding identity incl. any runtime override (marker checks/writes). */
    private String embeddingIdentity() {
        RuntimeLlmConfig runtime = runtimeConfig();
        return runtime != null ? runtime.embeddingIdentity()
                : EmbeddingIdentity.of(properties);
    }

    @EventListener
    public void onScanCompleted(ApiScanCompletedEvent event) {
        if (!PeerConfigParser.parse(properties.effectivePeers()).isEmpty()) {
            // Peers configured: the aggregated repository ingests local +
            // peer endpoints after its first fetch. Ingesting local-only
            // here would delete peer documents as stale on every startup.
            log.info("[APIScope] Peer services configured — aggregated "
                    + "indexing will run after the first peer fetch.");
            return;
        }
        try {
            ingest(event.endpoints(), false);
        } catch (ReindexAlreadyRunningException ex) {
            log.info("[APIScope] Startup ingest skipped: another ingest is already running.");
        } catch (IngestionException ex) {
            // Never fail host-app startup because embedding failed; a later
            // manual reindex can retry (the ingested flag stays unset).
            log.error("[APIScope] Startup ingestion failed. API Explorer still works; "
                    + "only AI chat results may be affected. Trigger a reindex to retry.", ex);
        }
    }

    /**
     * Forces a full re-ingest of all endpoints into the vector store.
     * Runs synchronously; failures are propagated to the caller instead of
     * being swallowed.
     *
     * @throws ReindexAlreadyRunningException if another ingest is in progress
     * @throws IngestionException if re-embedding, stale-document deletion, or
     *         persistence fails (the previously persisted store file is left
     *         untouched in that case)
     */
    public void reindex(List<ApiEndpointMetadata> endpoints) {
        ingest(endpoints, true);
    }

    /**
     * Non-forced ingest for peer aggregation refreshes: embeds the
     * aggregated endpoint set when it changed, deletes documents of
     * endpoints that disappeared (including a peer removed from the
     * configuration, even when the aggregated set is now empty), and
     * skips re-embedding when the index already matches exactly. Unlike
     * {@link #reindex}, an empty set is not an error here — it clears
     * stale documents instead of refusing.
     */
    public void refreshIngest(List<ApiEndpointMetadata> endpoints) {
        ingest(endpoints, false);
    }

    /** Consistent snapshot of the current ingestion state; cheap enough to poll. */
    public IngestStatus ingestStatus() {
        return statusTracker.snapshot(inProgress.get());
    }

    /** Plain-English summary plus the exception type; never the raw message. */
    private static String summarize(String summary, Throwable ex) {
        return summary + " (" + ex.getClass().getSimpleName() + ")";
    }

    /**
     * Explains a missing vector store in provider terms when a provider was
     * explicitly selected (missing embedding key, invalid provider, Groq
     * embeddings, missing provider dependency), so the status endpoint
     * shows the real reason instead of a generic failure. Contains no keys.
     */
    private String noVectorStoreSummary() {
        RuntimeLlmConfig runtime = runtimeConfig();
        if (runtime != null && runtime.embeddingProblem() != null) {
            return runtime.embeddingProblem();
        }
        LlmSettings settings = LlmSettings.resolve(properties.llm(), System::getenv);
        if (settings.embedding().problem() != null) {
            return settings.embedding().problem();
        }
        if (settings.embeddingSelected()) {
            return "No vector store configured — the '" + settings.embedding().provider()
                    + "' embedding provider did not start. Check the "
                    + settings.embedding().dependency()
                    + " dependency and the startup warnings.";
        }
        return "No vector store configured";
    }

    private void ingest(List<ApiEndpointMetadata> endpoints, boolean forced) {
        if (!inProgress.compareAndSet(false, true)) {
            throw new ReindexAlreadyRunningException("An APIScope reindex is already in progress.");
        }
        try {
            doIngest(endpoints, forced);
        } catch (IngestionException ex) {
            // The status summary was already recorded at the throw site in
            // doIngest/persist, where the failure kind is known. The exception
            // message itself may contain paths/URLs and is never exposed via
            // the status endpoint.
            throw ex;
        } catch (RuntimeException ex) {
            statusTracker.recordFailure(summarize("Indexing failed unexpectedly", ex));
            throw new IngestionException("Vector store ingestion failed: " + ex.getMessage(), ex);
        } finally {
            inProgress.set(false);
        }
    }

    private void doIngest(List<ApiEndpointMetadata> endpoints, boolean forced) {
        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore == null) {
            statusTracker.recordOutcome(noVectorStoreSummary());
            if (forced) {
                throw new IngestionException("No VectorStore available — cannot reindex. "
                        + "Configure an embedding model / vector store first.");
            }
            log.info("[APIScope] No VectorStore available — skipping ingest. AI chat will not work.");
            return;
        }

        RuntimeLlmConfig runtime = runtimeConfig();
        if (runtime != null && !runtime.embeddingConfigured()) {
            // Store exists (APIScope-owned) but no embedding model yet:
            // record the plain-English reason instead of failing inside
            // the embed call. Setting one in the LLM settings triggers
            // a reindex automatically.
            String problem = runtime.embeddingProblem();
            statusTracker.recordOutcome(problem);
            if (forced) {
                throw new IngestionException(problem);
            }
            log.info("[APIScope] No embedding model configured — skipping ingest.");
            return;
        }

        if (endpoints == null || endpoints.isEmpty()) {
            if (forced) {
                statusTracker.recordOutcome("No endpoints found to ingest");
                throw new IngestionException("No endpoints found to ingest — refusing to "
                        + "replace the existing index with an empty one.");
            }
            clearStaleDocuments(vectorStore);
            return;
        }

        List<Document> documents = EndpointDocuments.toDocuments(endpoints);
        if (documents.size() < endpoints.size()) {
            log.info("[APIScope] Collapsed {} near-duplicate endpoint documents "
                    + "for indexing (Explorer still shows all {} endpoints).",
                    endpoints.size() - documents.size(), endpoints.size());
        }
        Set<String> documentIds = new LinkedHashSet<>();
        documents.forEach(doc -> documentIds.add(doc.getId()));
        String fingerprint = EndpointDocuments.fingerprint(documents);

        if (!forced && statusTracker.ingested() && fingerprint.equals(statusTracker.ingestedFingerprint())) {
            // Index verified current for exactly these endpoints; clear any
            // error recorded by an intervening failed attempt.
            statusTracker.recordSuccess(documentIds, fingerprint, false);
            log.debug("[APIScope] Endpoints already ingested — skipping duplicate scan event.");
            return;
        }

        var marker = VectorStoreMarker.read(properties.vectorStorePath());
        if (!forced && marker.isPresent()
                && fingerprint.equals(marker.get().fingerprint())
                && documentIds.equals(marker.get().documentIds())
                && embeddingIdentity()
                        .equals(marker.get().embeddingIdentity())
                && persistedStorePresent(vectorStore)) {
            statusTracker.recordSuccess(documentIds, fingerprint, false);
            log.info("[APIScope] Vector store already contains the current {} endpoints — skipping ingest.",
                    documents.size());
            return;
        }

        if (!forced && marker.isPresent()
                && fingerprint.equals(marker.get().fingerprint())
                && !embeddingIdentity()
                        .equals(marker.get().embeddingIdentity())) {
            // Same endpoints, different embedding provider/model (or a
            // marker from an older version): the persisted vectors were
            // produced by another model, so re-embed once instead of
            // serving them as if they were current.
            log.info("[APIScope] Embedding provider/model changed since the "
                    + "vector store was written — re-ingesting endpoints.");
        }
        Set<String> previousIds = new LinkedHashSet<>(statusTracker.ingestedIds());
        marker.ifPresent(m -> previousIds.addAll(m.documentIds()));

        // Add replacements first (deterministic IDs overwrite in place), then
        // delete stale IDs. If embedding fails, the previous documents — and
        // the previously persisted store file — remain intact.
        try {
            vectorStore.add(documents);
        } catch (Exception ex) {
            statusTracker.recordFailure(summarize(
                    "Embedding failed — is the embedding model reachable?", ex));
            throw new IngestionException("Vector store ingestion failed: " + ex.getMessage(), ex);
        }

        Set<String> staleIds = new LinkedHashSet<>(previousIds);
        staleIds.removeAll(documentIds);
        deleteStale(vectorStore, staleIds);
        persist(vectorStore);
        writeMarker(fingerprint, documentIds);

        statusTracker.recordSuccess(documentIds, fingerprint, true);
        log.info("[APIScope] Ingested {} endpoint documents into the vector store.", documents.size());
    }

    /**
     * Empty aggregated set on a non-forced refresh (for example the last
     * peer was removed and the local app has no endpoints): delete every
     * previously ingested document instead of leaving stale results.
     * With nothing previously ingested this is the plain no-endpoints
     * outcome.
     */
    private void clearStaleDocuments(VectorStore vectorStore) {
        Set<String> previousIds = new LinkedHashSet<>(statusTracker.ingestedIds());
        VectorStoreMarker.read(properties.vectorStorePath())
                .ifPresent(marker -> previousIds.addAll(marker.documentIds()));
        if (previousIds.isEmpty()) {
            statusTracker.recordOutcome("No endpoints found to ingest");
            log.warn("[APIScope] No endpoints found to ingest. Is the host app a @SpringBootApplication?");
            return;
        }
        deleteStale(vectorStore, previousIds);
        persist(vectorStore);
        String fingerprint = EndpointDocuments.fingerprint(List.of());
        writeMarker(fingerprint, Set.of());
        statusTracker.recordSuccess(Set.of(), fingerprint, true);
        log.info("[APIScope] No endpoints remain — cleared the endpoint index.");
    }

    private void deleteStale(VectorStore vectorStore, Set<String> staleIds) {
        if (staleIds.isEmpty()) return;
        try {
            vectorStore.delete(List.copyOf(staleIds));
            log.info("[APIScope] Removed {} stale endpoint documents from the vector store.",
                    staleIds.size());
        } catch (Exception ex) {
            statusTracker.recordFailure(summarize(
                    "Could not remove stale documents from the vector store", ex));
            throw new IngestionException("Failed to delete "
                    + staleIds.size() + " stale documents: " + ex.getMessage(), ex);
        }
    }

    private void writeMarker(String fingerprint, Set<String> documentIds) {
        try {
            VectorStoreMarker.write(properties.vectorStorePath(), fingerprint,
                    embeddingIdentity(), documentIds);
        } catch (IOException | RuntimeException ex) {
            // Not fatal: the store itself is updated. Delete any previous
            // marker so a stale one cannot vouch for the new store; the
            // next startup then re-ingests instead of trusting the file.
            // Deliberately not recorded as lastError: the index is ready.
            VectorStoreMarker.delete(properties.vectorStorePath());
            log.warn("[APIScope] Could not write vector store marker: {}", ex.getMessage(), ex);
        }
    }

    /**
     * For the file-backed {@link SimpleVectorStore}, the persisted file must
     * actually exist before a marker can vouch for its contents (the marker
     * may outlive a deleted store file). External stores persist themselves.
     */
    private boolean persistedStorePresent(VectorStore vectorStore) {
        return !(vectorStore instanceof SimpleVectorStore)
                || new File(properties.vectorStorePath()).isFile();
    }

    /** Persists the in-memory store after a successful ingest; no-op for external stores. */
    private void persist(VectorStore vectorStore) {
        if (!(vectorStore instanceof SimpleVectorStore simpleStore)) return;
        File file = new File(properties.vectorStorePath());
        try {
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());
            simpleStore.save(file);
        } catch (IOException | RuntimeException ex) {
            statusTracker.recordFailure(summarize("Could not save the vector store", ex));
            throw new IngestionException("Ingested documents but could not persist the vector "
                    + "store to " + file.getAbsolutePath() + ": " + ex.getMessage(), ex);
        }
    }
}
