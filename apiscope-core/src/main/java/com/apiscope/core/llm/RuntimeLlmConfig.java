package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Runtime LLM configuration set from the UI (provider / model / API key
 * per chat and embedding side), layered above {@code apiscope.llm.*}
 * properties: a runtime override wins until cleared or the app restarts;
 * clearing reverts to the property-based configuration.
 *
 * <p>Keys live in memory only — never written to disk or properties
 * files, never logged, never returned to the frontend (only
 * {@code apiKeyConfigured} booleans leave this class, plus the internal
 * model-listing lookup). Applying a side builds the new client first
 * and swaps only on success, so invalid input changes nothing.</p>
 *
 * <p>Chat and embedding overrides are independent: changing chat never
 * rebuilds embeddings (no surprise Groq→Ollama re-pairing), and changing
 * embeddings is reported to the caller so it can trigger a reindex.
 * Embedding overrides only apply when APIScope owns the vector store;
 * a host-provided store keeps its own embedding model.</p>
 */
@Component
public class RuntimeLlmConfig {

    private static final Logger log = LoggerFactory.getLogger(RuntimeLlmConfig.class);

    static final int MAX_MODEL_LENGTH = 200;
    static final int MAX_API_KEY_LENGTH = 4096;

    /** Validation/apply failure with a plain-English message and HTTP status. */
    public static class LlmConfigException extends RuntimeException {
        private final int status;

        public LlmConfigException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    /** One side as the settings UI sees it. Never carries a key value. */
    public record SideView(String provider, String model,
                           boolean apiKeyRequired, boolean apiKeyConfigured,
                           boolean configured, String source, String problem) {
    }

    /** One provider the UI may offer, with honest capability/dependency state. */
    public record ProviderOption(String provider, boolean supportsEmbedding,
                                 boolean apiKeyRequired, String apiKeyEnvVar,
                                 String defaultChatModel,
                                 String defaultEmbeddingModel,
                                 boolean clientAvailable, String dependency) {
    }

    /** Everything the settings dialog needs in one read. */
    public record ConfigView(boolean runtimeConfigEnabled,
                             SideView chat, SideView embedding,
                             List<ProviderOption> providers) {
    }

    private record ChatOverride(LlmSettings.Side side, LlmPort delegate) {
    }

    private record EmbeddingOverride(LlmSettings.Side side, EmbeddingModel delegate) {
    }

    private final ApiScopeProperties properties;
    private final Function<String, String> env;
    private final Map<String, LlmProviderDefinition> definitions;
    private final Map<String, LlmClientFactory> factories;
    private final LlmUsageRecorder usageRecorder;
    private final LlmSettings initialSettings;
    private final DelegatingEmbeddingModel delegatingEmbeddingModel;

    private volatile ChatOverride chatOverride;
    private volatile EmbeddingOverride embeddingOverride;
    private volatile EmbeddingModel initialEmbeddingDelegate;
    private volatile boolean embeddingStoreOwned;

    @Autowired
    public RuntimeLlmConfig(ApiScopeProperties properties, Environment environment,
                            List<LlmClientFactory> factories,
                            LlmUsageRecorder usageRecorder) {
        this(properties, LlmSettings.envLookup(environment),
                LlmProviderDefinitions.load(), factories, usageRecorder);
    }

    /** Explicit registries, for tests. */
    public RuntimeLlmConfig(ApiScopeProperties properties,
                            Function<String, String> env,
                            Collection<LlmProviderDefinition> definitions,
                            Collection<LlmClientFactory> factories,
                            LlmUsageRecorder usageRecorder) {
        this.properties = properties;
        this.env = env == null ? name -> null : env;
        this.definitions = new LinkedHashMap<>();
        if (definitions != null) {
            definitions.forEach(d -> this.definitions.putIfAbsent(d.provider(), d));
        }
        this.factories = new LinkedHashMap<>();
        if (factories != null) {
            factories.forEach(f -> this.factories.putIfAbsent(f.provider(), f));
        }
        this.usageRecorder = usageRecorder;
        this.initialSettings = LlmSettings.resolve(
                properties == null ? null : properties.llm(), this.env,
                this.definitions.values());
        this.delegatingEmbeddingModel = new DelegatingEmbeddingModel(
                () -> {
                    EmbeddingOverride override = embeddingOverride;
                    return override != null ? override.delegate()
                            : initialEmbeddingDelegate;
                },
                () -> {
                    LlmSettings.Side side = effectiveEmbeddingSide();
                    return new DelegatingEmbeddingModel.Labels(
                            side.provider(), side.model());
                },
                usageRecorder);
    }

    // ------------------------------------------------------------------
    // Wiring from the vector-store configuration
    // ------------------------------------------------------------------

    /**
     * Called by the vector-store configuration when APIScope creates its
     * own store: registers the startup embedding delegate (may be null
     * when nothing was configured) and marks the store as APIScope-owned
     * so runtime embedding changes are allowed.
     */
    public void registerOwnedEmbeddingStore(EmbeddingModel initialDelegate) {
        this.initialEmbeddingDelegate = initialDelegate;
        this.embeddingStoreOwned = true;
    }

    /** The delegating model the APIScope-owned vector store is built over. */
    public DelegatingEmbeddingModel delegatingEmbeddingModel() {
        return delegatingEmbeddingModel;
    }

    // ------------------------------------------------------------------
    // Effective state (status endpoint, chat, mock data, ingestor)
    // ------------------------------------------------------------------

    /** Runtime chat delegate, or null when properties/host config applies. */
    public LlmPort chatDelegate() {
        ChatOverride override = chatOverride;
        return override == null ? null : override.delegate();
    }

    public boolean chatConfigured(boolean initialBeanPresent) {
        return chatOverride != null || initialBeanPresent;
    }

    public boolean embeddingConfigured() {
        return embeddingOverride != null || initialEmbeddingDelegate != null;
    }

    /** Effective provider identity for the status endpoint. No keys. */
    public LlmProviderInfo effectiveInfo() {
        return new LlmProviderInfo(
                toInfoSide(effectiveChatSide()),
                toInfoSide(effectiveEmbeddingSide()));
    }

    /**
     * Identity of the embedding setup that would produce vectors now:
     * runtime override when set, otherwise the property-based identity.
     * Recorded in the vector-store marker so a restart without the
     * runtime key re-ingests instead of trusting foreign vectors.
     */
    public String embeddingIdentity() {
        LlmSettings.Side side = effectiveEmbeddingSide();
        String provider = side.provider() == null ? "host" : side.provider();
        String model = side.model();
        if (model == null || model.isBlank()) {
            model = properties == null || properties.llm() == null
                    ? null : properties.llm().embeddingModel();
        }
        return provider + "|" + (model == null || model.isBlank()
                ? "unknown" : model.trim());
    }

    /** Plain-English embedding problem for status/ingest reporting, or null. */
    public String embeddingProblem() {
        if (embeddingConfigured()) return null;
        String problem = initialSettings.embedding().problem();
        if (problem != null) return problem;
        return "No embedding model is configured — set one in the LLM "
                + "settings (gear icon) or via apiscope.llm.* properties, "
                + "then reindex. AI Chat has no endpoint knowledge until then.";
    }

    /** Settings-dialog view: effective sides plus offerable providers. */
    public ConfigView view(boolean initialChatBeanPresent) {
        return new ConfigView(runtimeConfigEnabled(),
                sideView(effectiveChatSide(), chatOverride != null,
                        chatConfigured(initialChatBeanPresent)),
                sideView(effectiveEmbeddingSide(), embeddingOverride != null,
                        embeddingConfigured()),
                providerOptions());
    }

    public boolean runtimeConfigEnabled() {
        return properties == null || properties.llm() == null
                || properties.llm().runtimeConfigEnabled();
    }

    // ------------------------------------------------------------------
    // Apply / clear
    // ------------------------------------------------------------------

    /**
     * Applies a chat override. Blank model = provider default; blank key
     * = keep the environment/property key for that provider. Throws
     * {@link LlmConfigException} and changes nothing on invalid input.
     */
    public synchronized SideView applyChat(String provider, String model, String apiKey) {
        requireEnabled();
        LlmSettings.Side side = resolveSide("chat", provider, model, apiKey);
        LlmClientFactory factory = requireFactory(side);
        LlmPort delegate;
        try {
            delegate = factory.createChat(side, usageRecorder);
        } catch (RuntimeException ex) {
            throw new LlmConfigException(400,
                    "Could not create the '" + side.provider() + "' chat client. "
                            + "Check the model name and try again; nothing was changed.");
        }
        if (delegate == null) {
            throw new LlmConfigException(400,
                    "Could not create the '" + side.provider() + "' chat client; "
                            + "nothing was changed.");
        }
        chatOverride = new ChatOverride(side, delegate);
        log.info("[APIScope] LLM chat configured from the UI: provider={}, model='{}' "
                        + "(in memory only; restart reverts to properties)",
                side.provider(), side.model());
        return sideView(side, true, true);
    }

    /**
     * Applies an embedding override. The caller must trigger a reindex
     * afterwards: existing vectors came from the previous model.
     */
    public synchronized SideView applyEmbedding(String provider, String model,
                                                String apiKey) {
        requireEnabled();
        if (!embeddingStoreOwned) {
            throw new LlmConfigException(409,
                    "Embedding settings cannot be changed from the UI because "
                            + "this app provides its own vector store (or the "
                            + "vector-store library is missing), so APIScope does "
                            + "not own the embedding model. Configure embeddings "
                            + "in the host app instead; nothing was changed.");
        }
        LlmSettings.Side side = resolveSide("embedding", provider, model, apiKey);
        LlmClientFactory factory = requireFactory(side);
        EmbeddingModel delegate;
        try {
            delegate = factory.createEmbedding(side);
        } catch (RuntimeException ex) {
            throw new LlmConfigException(400,
                    "Could not create the '" + side.provider() + "' embedding "
                            + "client. Check the model name and try again; "
                            + "nothing was changed.");
        }
        if (delegate == null) {
            throw new LlmConfigException(400,
                    "Could not create the '" + side.provider() + "' embedding "
                            + "client; nothing was changed.");
        }
        embeddingOverride = new EmbeddingOverride(side, delegate);
        log.info("[APIScope] Embedding configured from the UI: provider={}, "
                        + "model='{}' (in memory only; reindex required)",
                side.provider(), side.model());
        return sideView(side, true, true);
    }

    /** Removes the chat override; property/host configuration applies again. */
    public synchronized SideView clearChat(boolean initialBeanPresent) {
        requireEnabled();
        chatOverride = null;
        log.info("[APIScope] Runtime LLM chat configuration cleared; "
                + "property/host configuration applies again.");
        return sideView(effectiveChatSide(), false,
                chatConfigured(initialBeanPresent));
    }

    /**
     * Removes the embedding override. The caller must trigger a reindex:
     * vectors return to the property-based model.
     */
    public synchronized SideView clearEmbedding() {
        requireEnabled();
        embeddingOverride = null;
        log.info("[APIScope] Runtime embedding configuration cleared; "
                + "property/host configuration applies again (reindex required).");
        return sideView(effectiveEmbeddingSide(), false, embeddingConfigured());
    }

    // ------------------------------------------------------------------
    // Model listing support (internal; keys never leave the backend)
    // ------------------------------------------------------------------

    /**
     * Key to list {@code provider}'s models with, from a runtime override
     * for that provider. Internal use only — never log or return this.
     */
    public String apiKeyForModelListing(String provider) {
        if (provider == null) return null;
        ChatOverride chat = chatOverride;
        if (chat != null && provider.equals(chat.side().provider())
                && chat.side().apiKey() != null) {
            return chat.side().apiKey();
        }
        EmbeddingOverride embedding = embeddingOverride;
        if (embedding != null && provider.equals(embedding.side().provider())) {
            return embedding.side().apiKey();
        }
        return null;
    }

    /** Effective chat provider for default model listing, or null for host. */
    public String effectiveChatProvider() {
        String provider = effectiveChatSide().provider();
        return provider == null || "host".equals(provider) ? null : provider;
    }

    /** Configured chat model when {@code provider} is the effective chat side. */
    public String configuredChatModel(String provider) {
        LlmSettings.Side side = effectiveChatSide();
        return provider != null && provider.equals(side.provider())
                ? side.model() : null;
    }

    /** Configured embedding model when {@code provider} is the effective side. */
    public String configuredEmbeddingModel(String provider) {
        LlmSettings.Side side = effectiveEmbeddingSide();
        return provider != null && provider.equals(side.provider())
                ? side.model() : null;
    }

    // ------------------------------------------------------------------
    // Resolution helpers
    // ------------------------------------------------------------------

    private LlmSettings.Side effectiveChatSide() {
        ChatOverride override = chatOverride;
        return override != null ? override.side() : initialSettings.chat();
    }

    private LlmSettings.Side effectiveEmbeddingSide() {
        EmbeddingOverride override = embeddingOverride;
        return override != null ? override.side() : initialSettings.embedding();
    }

    private void requireEnabled() {
        if (!runtimeConfigEnabled()) {
            throw new LlmConfigException(403,
                    "Runtime LLM configuration is disabled "
                            + "(apiscope.llm.runtime-config-enabled=false). "
                            + "Configure the LLM via apiscope.llm.* properties "
                            + "and restart instead; nothing was changed.");
        }
    }

    private LlmClientFactory requireFactory(LlmSettings.Side side) {
        LlmClientFactory factory = factories.get(side.provider());
        if (factory == null) {
            throw new LlmConfigException(400,
                    "The '" + side.provider() + "' client library ("
                            + side.dependency() + ") is not on the classpath — "
                            + "add it and restart the app, then try again. "
                            + "Nothing was changed.");
        }
        return factory;
    }

    /**
     * Validates one side's input and resolves defaults/key/base URL.
     * A blank entered key falls back to the provider's environment
     * variable, then to a property key that was configured for this
     * same provider — a key entered for a different provider is never
     * silently reused.
     */
    private LlmSettings.Side resolveSide(String capability, String providerInput,
                                         String modelInput, String apiKeyInput) {
        String provider = providerInput == null
                ? null : providerInput.trim().toLowerCase(Locale.ROOT);
        if (provider == null || provider.isBlank()) {
            throw new LlmConfigException(400,
                    "Choose a " + capability + " provider — use "
                            + String.join(", ", definitions.keySet()) + ".");
        }
        LlmProviderDefinition definition = definitions.get(provider);
        if (definition == null) {
            throw new LlmConfigException(400,
                    "Unknown LLM provider '" + provider + "' — use "
                            + String.join(", ", definitions.keySet())
                            + ". Nothing was changed.");
        }
        boolean embedding = "embedding".equals(capability);
        if (embedding && !definition.supportsEmbedding()) {
            throw new LlmConfigException(400,
                    "'" + provider + "' has no embeddings API — choose "
                            + embeddingCapableNames() + " for embeddings. "
                            + "Nothing was changed.");
        }
        String model = blankToNull(modelInput);
        if (model != null && model.chars().anyMatch(
                c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new LlmConfigException(400,
                    "The model name contains spaces or control characters — "
                            + "paste the exact model id. Nothing was changed.");
        }
        if (model != null && model.length() > MAX_MODEL_LENGTH) {
            throw new LlmConfigException(400,
                    "The model name is too long (max " + MAX_MODEL_LENGTH
                            + " characters). Nothing was changed.");
        }
        if (model == null) {
            model = embedding ? definition.defaultEmbeddingModel()
                    : definition.defaultChatModel();
        }
        String enteredKey = blankToNull(apiKeyInput);
        if (enteredKey != null && enteredKey.length() > MAX_API_KEY_LENGTH) {
            throw new LlmConfigException(400,
                    "The API key is too long. Check you pasted only the key; "
                            + "nothing was changed.");
        }
        String apiKey = null;
        if (definition.apiKeyRequired()) {
            apiKey = firstNonBlank(enteredKey,
                    env.apply(definition.apiKeyEnvVar()),
                    propertyKeyFor(capability, provider));
            if (apiKey == null) {
                throw new LlmConfigException(400,
                        "An API key is required for '" + provider + "' — enter "
                                + "one above, or set " + definition.apiKeyEnvVar()
                                + " in the environment. Nothing was changed.");
            }
        }
        return new LlmSettings.Side(provider, model,
                baseUrlFor(capability, provider, definition), apiKey,
                definition.apiKeyRequired(), apiKey != null,
                definition.apiKeyEnvVar(), definition.dependency(), null);
    }

    /** Property key configured for this same provider/side, else null. */
    private String propertyKeyFor(String capability, String provider) {
        ApiScopeProperties.Llm llm = properties == null ? null : properties.llm();
        if (llm == null) return null;
        if ("chat".equals(capability)) {
            return provider.equals(llm.provider()) ? llm.apiKey() : null;
        }
        boolean embeddingSideMatches = provider.equals(llm.embeddingProvider())
                || (llm.embeddingProvider() == null && provider.equals(llm.provider()));
        if (embeddingSideMatches && llm.embeddingApiKey() != null) {
            return llm.embeddingApiKey();
        }
        return provider.equals(llm.provider()) ? llm.apiKey() : null;
    }

    private String baseUrlFor(String capability, String provider,
                              LlmProviderDefinition definition) {
        ApiScopeProperties.Llm llm = properties == null ? null : properties.llm();
        if (llm != null) {
            if ("embedding".equals(capability)
                    && provider.equals(llm.embeddingProvider())
                    && llm.embeddingBaseUrl() != null) {
                return llm.embeddingBaseUrl();
            }
            if (provider.equals(llm.provider()) && llm.baseUrl() != null) {
                return llm.baseUrl();
            }
        }
        return definition.defaultBaseUrl();
    }

    private String embeddingCapableNames() {
        return String.join(", ", definitions.values().stream()
                .filter(LlmProviderDefinition::supportsEmbedding)
                .map(LlmProviderDefinition::provider).toList());
    }

    private List<ProviderOption> providerOptions() {
        return definitions.values().stream()
                .map(definition -> new ProviderOption(
                        definition.provider(), definition.supportsEmbedding(),
                        definition.apiKeyRequired(), definition.apiKeyEnvVar(),
                        definition.defaultChatModel(),
                        definition.defaultEmbeddingModel(),
                        factories.containsKey(definition.provider()),
                        definition.dependency()))
                .toList();
    }

    private static SideView sideView(LlmSettings.Side side, boolean runtimeOverride,
                                     boolean configured) {
        return new SideView(side.provider(), side.model(), side.apiKeyRequired(),
                side.apiKeyConfigured(), configured,
                runtimeOverride ? "runtime"
                        : "host".equals(side.provider()) ? "host" : "properties",
                side.problem());
    }

    private static LlmProviderInfo.Side toInfoSide(LlmSettings.Side side) {
        return new LlmProviderInfo.Side(side.provider(), side.model(),
                side.apiKeyRequired(), side.apiKeyConfigured());
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }
}
