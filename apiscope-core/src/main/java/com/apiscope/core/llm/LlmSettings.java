package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Provider <b>selection</b> logic only: resolves {@code apiscope.llm.*}
 * properties + environment-variable keys against the registered
 * {@link LlmProviderDefinition}s into one {@link Side} per chat/embedding.
 * Provider construction lives in each provider's own file; status reporting
 * consumes {@link #toInfo()}; neither duplicates this logic.
 *
 * <ul>
 *   <li>Provider unset → both sides {@code "host"} (host app's own beans,
 *       original behaviour).</li>
 *   <li>Embedding defaults to the chat provider when it supports
 *       embeddings; a chat-only provider (Groq) pairs with the first
 *       embedding-capable registered provider (Ollama). Explicitly selecting
 *       a chat-only embedding provider is a reported problem.</li>
 *   <li>Keys: chat {@code api-key} → provider env var; embedding
 *       {@code embedding-api-key} → embedding env var → chat {@code api-key}
 *       only when same provider. Never logged/returned; {@link Side}
 *       masks them in {@code toString()}.</li>
 *   <li>Unknown provider / missing key / no definitions on classpath →
 *       {@link Side#problem()} explanation, never an exception.</li>
 * </ul>
 */
public record LlmSettings(Side chat, Side embedding,
                          boolean chatSelected, boolean embeddingSelected) {

    /** One resolved side; {@code apiKey} is for construction only. */
    public record Side(String provider, String model, String baseUrl, String apiKey,
                       boolean apiKeyRequired, boolean apiKeyConfigured,
                       String apiKeyEnvVar, String dependency, String problem) {

        /** True when a provider was selected for this side and can be constructed. */
        public boolean usable() {
            return problem == null && !"host".equals(provider);
        }

        @Override
        public String toString() {
            return "Side[provider=" + provider + ", model=" + model
                    + ", baseUrl=" + stripUserInfo(baseUrl)
                    + ", apiKey=" + (apiKey == null ? "null" : "***")
                    + ", apiKeyRequired=" + apiKeyRequired
                    + ", apiKeyConfigured=" + apiKeyConfigured
                    + ", apiKeyEnvVar=" + apiKeyEnvVar + ", dependency=" + dependency
                    + ", problem=" + problem + "]";
        }
    }

    /** Base URL without any {@code user:password@} userinfo, for logging. */
    static String stripUserInfo(String url) {
        if (url == null) return null;
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int authorityStart = schemeEnd + 3;
        int authorityEnd = url.length();
        for (int i = authorityStart; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        int at = url.lastIndexOf('@', authorityEnd - 1);
        return at < authorityStart ? url
                : url.substring(0, authorityStart) + "***@"
                        + url.substring(at + 1);
    }

    /** Resolves against ServiceLoader-registered provider definitions. */
    public static LlmSettings resolve(ApiScopeProperties.Llm llm,
                                      Function<String, String> envLookup) {
        return resolve(llm, envLookup, LlmProviderDefinitions.load());
    }

    /** Resolves against explicit definitions (tests, custom registries). */
    public static LlmSettings resolve(ApiScopeProperties.Llm llm,
                                      Function<String, String> envLookup,
                                      Collection<LlmProviderDefinition> definitions) {
        ApiScopeProperties.Llm props = llm == null ? ApiScopeProperties.Llm.none() : llm;
        Function<String, String> env = envLookup == null ? name -> null : envLookup;
        Map<String, LlmProviderDefinition> byName = new LinkedHashMap<>();
        if (definitions != null) {
            definitions.forEach(d -> byName.putIfAbsent(d.provider(), d));
        }
        String provider = props.provider();
        String embeddingProp = props.embeddingProvider();
        return new LlmSettings(
                resolveChat(props, env, provider, byName),
                resolveEmbedding(props, env, provider, embeddingProp, byName),
                provider != null,
                embeddingProp != null || provider != null);
    }

    /** Resolves from the {@link Environment} (conditions run before the properties bean). */
    public static LlmSettings resolve(Environment environment) {
        ApiScopeProperties.Llm llm = Binder.get(environment)
                .bind("apiscope.llm", Bindable.of(ApiScopeProperties.Llm.class))
                .orElseGet(ApiScopeProperties.Llm::none);
        return resolve(llm, envLookup(environment));
    }

    /** Env lookup: environment first (blank explicitly clears), then {@code System.getenv}. */
    public static Function<String, String> envLookup(Environment environment) {
        return name -> {
            String value = environment == null
                    ? null : environment.getProperty(name);
            return value != null ? value : System.getenv(name);
        };
    }

    /** Status-endpoint view (no keys, no base URLs). */
    public LlmProviderInfo toInfo() {
        return new LlmProviderInfo(toInfoSide(chat), toInfoSide(embedding));
    }

    private static LlmProviderInfo.Side toInfoSide(Side side) {
        return new LlmProviderInfo.Side(side.provider(), side.model(),
                side.apiKeyRequired(), side.apiKeyConfigured());
    }

    private static Side resolveChat(ApiScopeProperties.Llm props,
                                    Function<String, String> env, String provider,
                                    Map<String, LlmProviderDefinition> byName) {
        if (provider == null) return hostSide(null);
        LlmProviderDefinition def = byName.get(provider);
        if (def == null) return hostSide(unknownProvider("provider", provider, byName)
                + " AI chat is not configured.");
        String apiKey = def.apiKeyRequired()
                ? firstNonBlank(props.apiKey(), env.apply(def.apiKeyEnvVar())) : null;
        String problem = def.apiKeyRequired() && apiKey == null
                ? "Chat is not configured — set " + def.apiKeyEnvVar()
                        + " or apiscope.llm.api-key for the '" + provider + "' provider."
                : null;
        return new Side(provider, firstNonBlank(props.chatModel(), def.defaultChatModel()),
                firstNonBlank(props.baseUrl(), def.defaultBaseUrl()), apiKey,
                def.apiKeyRequired(), apiKey != null, def.apiKeyEnvVar(),
                def.dependency(), problem);
    }

    private static Side resolveEmbedding(ApiScopeProperties.Llm props,
                                         Function<String, String> env, String provider,
                                         String embeddingProp,
                                         Map<String, LlmProviderDefinition> byName) {
        String embeddingProvider = embeddingProp;
        if (embeddingProvider == null) {
            if (provider == null) return hostSide(null);
            LlmProviderDefinition chatDef = byName.get(provider);
            if (chatDef == null) return hostSide(unknownProvider("provider", provider, byName)
                    + " Embedding/indexing is not configured.");
            embeddingProvider = chatDef.supportsEmbedding() ? provider
                    : byName.values().stream().filter(LlmProviderDefinition::supportsEmbedding)
                            .map(LlmProviderDefinition::provider).findFirst().orElse(provider);
        }
        LlmProviderDefinition def = byName.get(embeddingProvider);
        if (def == null) return hostSide(
                unknownProvider("embedding-provider", embeddingProvider, byName)
                        + " Embedding/indexing is not configured.");
        if (!def.supportsEmbedding()) {
            return new Side(embeddingProvider, null, null, null, false, false,
                    def.apiKeyEnvVar(), def.dependency(),
                    "'" + embeddingProvider + "' has no embeddings API — set "
                            + "apiscope.llm.embedding-provider to "
                            + embeddingCapableNames(byName)
                            + ". Embedding/indexing is not configured.");
        }
        String apiKey = def.apiKeyRequired()
                ? firstNonBlank(props.embeddingApiKey(), env.apply(def.apiKeyEnvVar()),
                        embeddingProvider.equals(provider) ? props.apiKey() : null)
                : null;
        String problem = def.apiKeyRequired() && apiKey == null
                ? "Embedding is not configured — set " + def.apiKeyEnvVar()
                        + " or apiscope.llm.embedding-api-key for the '"
                        + embeddingProvider + "' embedding provider. "
                        + "Indexing/AI search will be unavailable until then."
                : null;
        return new Side(embeddingProvider,
                firstNonBlank(props.embeddingModel(), def.defaultEmbeddingModel()),
                firstNonBlank(props.embeddingBaseUrl(),
                        embeddingProvider.equals(provider) ? props.baseUrl() : null,
                        def.defaultBaseUrl()),
                apiKey, def.apiKeyRequired(), apiKey != null, def.apiKeyEnvVar(),
                def.dependency(), problem);
    }

    private static String unknownProvider(String property, String value,
                                          Map<String, LlmProviderDefinition> byName) {
        if (byName.isEmpty()) {
            return "LLM provider '" + value + "' is selected but no provider definitions "
                    + "are on the classpath — add the APIScope starter.";
        }
        return "Invalid apiscope.llm." + property + " '" + value + "' — use "
                + String.join(", ", byName.keySet()) + ".";
    }

    private static String embeddingCapableNames(Map<String, LlmProviderDefinition> byName) {
        return byName.values().stream().filter(LlmProviderDefinition::supportsEmbedding)
                .map(LlmProviderDefinition::provider).collect(Collectors.joining(", "));
    }

    private static Side hostSide(String problem) {
        return new Side("host", null, null, null, false, false, null, null, problem);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }
}
