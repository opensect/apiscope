package com.apiscope.core.config;

import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.llm.RuntimeLlmConfig;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * NOT picked up by @ComponentScan — registered explicitly via
 * ApiScopeAutoConfiguration only when SimpleVectorStore is on the classpath.
 */
@Configuration(proxyBeanMethods = false)
public class VectorStoreConfig {

    private static final Logger log = LoggerFactory.getLogger(VectorStoreConfig.class);

    private final ApiScopeProperties properties;
    private final ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider;
    private final Environment environment;
    private SimpleVectorStore store;
    /** True only when a marker-verified store was loaded from disk. */
    private boolean loadedValidData;

    @Autowired
    public VectorStoreConfig(ApiScopeProperties properties,
                             ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider,
                             Environment environment) {
        this.properties = properties;
        this.runtimeConfigProvider = runtimeConfigProvider;
        this.environment = environment;
    }

    /** Compatibility constructor without runtime LLM configuration. */
    public VectorStoreConfig(ApiScopeProperties properties) {
        this(properties, null, null);
    }

    /**
     * APIScope's own vector store, built over a delegating embedding
     * model so the embedding provider/model/key can be changed at
     * runtime from the LLM settings without rebuilding the store. The
     * initial delegate is the model APIScope constructed for an
     * explicitly selected provider, else — only when no provider was
     * selected — the host app's own {@link EmbeddingModel} bean, else
     * none (embed calls then fail with a plain-English message until
     * one is configured; the host app still starts). A host-defined
     * {@link VectorStore} bean still wins over this method, and then
     * runtime embedding changes are refused with an explanation.
     */
    @Bean
    @ConditionalOnMissingBean(VectorStore.class)
    public VectorStore apiscopeVectorStore(
            ObjectProvider<ApiscopeEmbeddingModel> apiscopeModelProvider,
            ObjectProvider<EmbeddingModel> hostModelProvider) {
        EmbeddingModel initialDelegate = initialDelegate(
                apiscopeModelProvider, hostModelProvider);
        RuntimeLlmConfig runtime = runtimeConfigProvider == null
                ? null : runtimeConfigProvider.getIfAvailable();
        if (runtime == null) {
            // Core used without the runtime-config component: previous
            // behaviour — no store at all without an embedding model.
            return initialDelegate == null ? null : createStore(initialDelegate);
        }
        runtime.registerOwnedEmbeddingStore(initialDelegate);
        return createStore(runtime.delegatingEmbeddingModel());
    }

    private EmbeddingModel initialDelegate(
            ObjectProvider<ApiscopeEmbeddingModel> apiscopeModelProvider,
            ObjectProvider<EmbeddingModel> hostModelProvider) {
        ApiscopeEmbeddingModel apiscopeModel = apiscopeModelProvider.getIfAvailable();
        if (apiscopeModel != null) return apiscopeModel.model();
        LlmSettings settings = LlmSettings.resolve(properties.llm(),
                LlmSettings.envLookup(environment));
        if (settings.embeddingSelected()) {
            // Provider selected but its embedding side could not start
            // (missing key/dependency): never silently index with a
            // different model than the user selected.
            return null;
        }
        try {
            return hostModelProvider.getIfAvailable();
        } catch (RuntimeException ex) {
            // Ambiguous host embedding beans must not break startup.
            log.warn("[APIScope] Could not resolve a unique host EmbeddingModel "
                    + "bean ({}); indexing stays unavailable until an embedding "
                    + "model is configured.", ex.getClass().getSimpleName());
            return null;
        }
    }

    private VectorStore createStore(EmbeddingModel embeddingModel) {
        store = SimpleVectorStore.builder(embeddingModel).build();
        File file = new File(properties.vectorStorePath());
        if (!file.exists()) {
            log.info("[APIScope] No vector store at '{}' — will ingest on startup.", file.getAbsolutePath());
            return store;
        }
        var marker = VectorStoreMarker.read(properties.vectorStorePath());
        if (marker.isEmpty()
                || !EmbeddingIdentity.of(properties)
                        .equals(marker.get().embeddingIdentity())) {
            // A store file with no readable marker may be empty, the result
            // of a failed ingest, or written by an older version; a marker
            // naming a different embedding provider/model (or none, from an
            // older version) means the vectors were produced by another
            // model. Quarantine store + marker and re-ingest from scratch
            // instead of trusting either.
            log.warn("[APIScope] Vector store at {} has no usable ingestion marker "
                    + "for the current embedding provider/model — it may be empty, "
                    + "incomplete, from an older APIScope version, or embedded with "
                    + "a different model. Quarantining it and re-ingesting on "
                    + "startup.", file.getAbsolutePath());
            quarantine(file);
            return store;
        }
        try {
            store.load(file);
            loadedValidData = true;
            log.info("[APIScope] Vector store loaded from {}", file.getAbsolutePath());
        } catch (Exception ex) {
            // A corrupt store file must never crash the host application:
            // quarantine it, start empty, and let startup ingestion rebuild it.
            log.warn("[APIScope] Vector store at {} is corrupt or unreadable — quarantining it "
                    + "and starting with an empty store. Endpoints will be re-ingested.",
                    file.getAbsolutePath(), ex);
            store = SimpleVectorStore.builder(embeddingModel).build();
            quarantine(file);
        }
        return store;
    }

    @PreDestroy
    public void saveOnShutdown() {
        if (store == null) return;
        // Only persist data known to be valid. A successful ingest already
        // persists the store immediately (see ApiDocumentIngestor), so the
        // shutdown save only matters for a marker-verified store loaded at
        // startup. Saving anything else — an empty store, or one whose
        // ingestion failed — could leave a file that a stale marker then
        // vouches for on the next startup.
        if (!loadedValidData) {
            log.info("[APIScope] Skipping vector store save on shutdown — no marker-verified "
                    + "store was loaded (successful ingestion persists immediately).");
            return;
        }
        File file = new File(properties.vectorStorePath());
        try {
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());
            store.save(file);
            log.info("[APIScope] Vector store saved to {}", file.getAbsolutePath());
        } catch (Exception ex) {
            log.warn("[APIScope] Could not save vector store to {}: {}",
                    file.getAbsolutePath(), ex.getMessage(), ex);
        }
    }

    /**
     * Moves a bad/untrusted store file aside (or deletes it if the move
     * fails), together with its marker — a leftover marker must never
     * vouch for a store file written later.
     */
    private void quarantine(File file) {
        VectorStoreMarker.delete(properties.vectorStorePath());
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        Path source = file.toPath();
        Path target = source.resolveSibling(file.getName() + ".quarantined-" + timestamp);
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            log.warn("[APIScope] Quarantined vector store file to {}", target.toAbsolutePath());
        } catch (IOException moveEx) {
            try {
                Files.deleteIfExists(source);
                log.warn("[APIScope] Deleted unusable vector store file {}", file.getAbsolutePath());
            } catch (IOException deleteEx) {
                log.error("[APIScope] Could not quarantine or delete vector store file {} — "
                        + "please remove it manually.", file.getAbsolutePath(), deleteEx);
            }
        }
    }
}
