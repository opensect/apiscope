package com.apiscope.core.llm.models;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.LlmProviderDefinition;
import com.apiscope.core.llm.LlmProviderDefinitions;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.llm.RuntimeLlmConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Resolves which provider's models to list and with what key/base URL,
 * delegates the upstream call to that provider's {@link LlmModelCatalog},
 * then sorts and marks the currently configured models.
 *
 * <p>The requested provider does not have to be the selected chat/embedding
 * provider: with only {@code GEMINI_API_KEY} set, {@code ?provider=gemini}
 * lists Gemini models so the user can sanity-check model names before
 * selecting the provider. Base-URL/model overrides from
 * {@code apiscope.llm.*} apply only to the side that provider is selected
 * for; otherwise the provider defaults apply. Keys come from properties /
 * environment only and are never logged or returned.</p>
 */
@Service
public class LlmModelCatalogService {

    private final ApiScopeProperties properties;
    private final Environment environment;
    private final Collection<LlmProviderDefinition> definitions;
    private final Collection<LlmModelCatalog> catalogs;
    private final ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider;

    @Autowired
    public LlmModelCatalogService(ApiScopeProperties properties, Environment environment,
                                  ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider) {
        this(properties, environment,
                LlmProviderDefinitions.load(), LlmModelCatalogs.load(),
                runtimeConfigProvider);
    }

    /** Explicit registries, for tests. */
    public LlmModelCatalogService(ApiScopeProperties properties, Environment environment,
                                  Collection<LlmProviderDefinition> definitions,
                                  Collection<LlmModelCatalog> catalogs) {
        this(properties, environment, definitions, catalogs, null);
    }

    /** Explicit registries plus runtime config, for tests. */
    public LlmModelCatalogService(ApiScopeProperties properties, Environment environment,
                                  Collection<LlmProviderDefinition> definitions,
                                  Collection<LlmModelCatalog> catalogs,
                                  ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider) {
        this.properties = properties;
        this.environment = environment;
        this.definitions = definitions == null ? List.of() : definitions;
        this.catalogs = catalogs == null ? List.of() : catalogs;
        this.runtimeConfigProvider = runtimeConfigProvider;
    }

    private RuntimeLlmConfig runtimeConfig() {
        return runtimeConfigProvider == null
                ? null : runtimeConfigProvider.getIfAvailable();
    }

    /**
     * Models for {@code requestedProvider} (blank = the configured chat
     * provider). Throws {@link ModelCatalogException} with a plain-English
     * message for every failure — never a silent empty list.
     */
    public LlmModelsResponse listModels(String requestedProvider) {
        return listModels(requestedProvider, null);
    }

    /**
     * As {@link #listModels(String)}, but an API key entered in the LLM
     * settings (not yet saved) takes precedence, then a runtime-configured
     * key for that provider, then properties/environment. The entered key
     * is used for this one upstream call only — never stored, logged, or
     * returned.
     */
    public LlmModelsResponse listModels(String requestedProvider, String enteredApiKey) {
        ApiScopeProperties.Llm llm = properties.llm();
        Function<String, String> env = LlmSettings.envLookup(environment);
        LlmSettings settings = LlmSettings.resolve(llm, env, definitions);

        String provider = normalise(requestedProvider);
        if (provider == null) provider = selectedChatProvider(settings);
        LlmProviderDefinition definition = definitionFor(provider);
        LlmModelCatalog catalog = catalogFor(provider);

        RuntimeLlmConfig runtime = runtimeConfig();
        boolean chatSide = provider.equals(settings.chat().provider())
                || provider.equals(runtime == null ? null
                        : runtime.effectiveChatProvider());
        boolean embeddingSide = provider.equals(settings.embedding().provider())
                || (runtime != null
                        && runtime.configuredEmbeddingModel(provider) != null);
        String apiKey = firstNonBlank(enteredApiKey,
                runtime == null ? null : runtime.apiKeyForModelListing(provider),
                resolveKey(definition, settings, chatSide, embeddingSide, env));
        if (definition.apiKeyRequired() && apiKey == null) {
            throw new ModelCatalogException(ModelCatalogException.Kind.NOT_CONFIGURED,
                    "No API key is set for " + provider + " — enter one in "
                            + "the LLM settings, or set "
                            + definition.apiKeyEnvVar()
                            + " (or apiscope.llm.api-key) and restart the app, "
                            + "then try again.");
        }
        String baseUrl = chatSide && settings.chat().baseUrl() != null
                ? settings.chat().baseUrl()
                : embeddingSide && settings.embedding().baseUrl() != null
                        ? settings.embedding().baseUrl()
                        : definition.defaultBaseUrl();

        List<LlmModelInfo> models = catalog.listModels(new ModelCatalogRequest(
                baseUrl, apiKey, llm.modelsTimeoutSeconds(), llm.modelsPageSize()));

        String configuredChat = runtime != null
                && runtime.configuredChatModel(provider) != null
                ? runtime.configuredChatModel(provider)
                : chatSide ? settings.chat().model() : null;
        String configuredEmbedding = runtime != null
                && runtime.configuredEmbeddingModel(provider) != null
                ? runtime.configuredEmbeddingModel(provider)
                : embeddingSide ? settings.embedding().model() : null;
        List<LlmModelInfo> marked = (models == null ? List.<LlmModelInfo>of() : models)
                .stream()
                .filter(model -> model != null && model.id() != null
                        && !model.id().isBlank())
                .map(model -> model.withConfigured(
                        sameModel(model.id(), configuredChat),
                        sameModel(model.id(), configuredEmbedding)))
                .sorted(MODEL_ORDER)
                .toList();
        return new LlmModelsResponse(provider, configuredChat, configuredEmbedding, marked);
    }

    /** Chat-capable first, then embedding-only, then the rest; A–Z by id. */
    private static final Comparator<LlmModelInfo> MODEL_ORDER =
            Comparator.comparingInt((LlmModelInfo model) ->
                            model.chat() ? 0 : model.embedding() ? 1 : 2)
                    .thenComparing(LlmModelInfo::id, String.CASE_INSENSITIVE_ORDER);

    private String selectedChatProvider(LlmSettings settings) {
        RuntimeLlmConfig runtime = runtimeConfig();
        String provider = runtime != null && runtime.effectiveChatProvider() != null
                ? runtime.effectiveChatProvider() : settings.chat().provider();
        if (provider == null || "host".equals(provider)) {
            throw new ModelCatalogException(ModelCatalogException.Kind.NOT_CONFIGURED,
                    "No LLM provider is selected, so there is no model list to show. "
                            + "Set apiscope.llm.provider (for example gemini) or pass "
                            + "?provider=gemini with that provider's API key set.");
        }
        return provider;
    }

    private LlmProviderDefinition definitionFor(String provider) {
        return definitions.stream()
                .filter(definition -> definition != null
                        && provider.equals(definition.provider()))
                .findFirst()
                .orElseThrow(() -> new ModelCatalogException(
                        ModelCatalogException.Kind.NOT_CONFIGURED,
                        "Unknown LLM provider '" + provider + "' — use "
                                + knownProviders() + "."));
    }

    private LlmModelCatalog catalogFor(String provider) {
        return catalogs.stream()
                .filter(catalog -> catalog != null
                        && provider.equals(catalog.provider()))
                .findFirst()
                .orElseThrow(() -> new ModelCatalogException(
                        ModelCatalogException.Kind.NOT_CONFIGURED,
                        "Model listing is not available for '" + provider
                                + "' in this app — add the APIScope starter so the "
                                + "provider catalogue is on the classpath."));
    }

    private String resolveKey(LlmProviderDefinition definition, LlmSettings settings,
                              boolean chatSide, boolean embeddingSide,
                              Function<String, String> env) {
        if (!definition.apiKeyRequired()) return null;
        if (chatSide && settings.chat().apiKey() != null) return settings.chat().apiKey();
        if (embeddingSide && settings.embedding().apiKey() != null) {
            return settings.embedding().apiKey();
        }
        String fromEnv = env.apply(definition.apiKeyEnvVar());
        if (fromEnv != null && !fromEnv.isBlank()) return fromEnv.trim();
        // Honour apiscope.llm.api-key even for a provider that is not the
        // selected one, as the not-configured message promises.
        String fromProperties = properties.llm() == null
                ? null : properties.llm().apiKey();
        return fromProperties == null || fromProperties.isBlank()
                ? null : fromProperties.trim();
    }

    /**
     * Model-id equality across provider spellings: Gemini's {@code models/}
     * resource prefix and Ollama's implicit {@code :latest} tag are
     * ignored on both sides, so configuring {@code llama3.2} still marks
     * the listed {@code llama3.2:latest} (and vice versa).
     */
    static boolean sameModel(String first, String second) {
        if (first == null || second == null) return false;
        return normaliseModel(first).equals(normaliseModel(second));
    }

    private static String normaliseModel(String model) {
        String normalised = model.trim().toLowerCase(Locale.ROOT);
        if (normalised.startsWith("models/")) {
            normalised = normalised.substring("models/".length());
        }
        if (normalised.endsWith(":latest")) {
            normalised = normalised.substring(
                    0, normalised.length() - ":latest".length());
        }
        return normalised;
    }

    private String knownProviders() {
        List<String> names = definitions.stream()
                .filter(definition -> definition != null
                        && definition.provider() != null)
                .map(LlmProviderDefinition::provider).toList();
        return names.isEmpty() ? "a provider from the APIScope starter"
                : String.join(", ", names);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static String normalise(String provider) {
        if (provider == null || provider.isBlank()) return null;
        return provider.trim().toLowerCase(Locale.ROOT);
    }
}
