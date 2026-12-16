package com.apiscope.core.llm;

/**
 * What one LLM provider is: its property value, default models/endpoint,
 * API-key environment variable, and the dependency that provides its client
 * library. Implemented once per provider, inside that provider's own
 * configuration file in the starter, and discovered via
 * {@link java.util.ServiceLoader} (see {@link LlmProviderDefinitions}).
 *
 * <p>Adding a fifth provider means one new provider file implementing this
 * interface (plus its chat/embedding construction) and one line each in the
 * starter's {@code AutoConfiguration.imports} and {@code META-INF/services}
 * registration files — no edits to existing provider files, selection logic,
 * chat, or ingestion code.</p>
 *
 * <p>Capability is declared honestly: a provider without an embeddings API
 * (Groq) returns {@code null} from {@link #defaultEmbeddingModel()} instead
 * of faking embedding support.</p>
 */
public interface LlmProviderDefinition {

    /** Property value, e.g. {@code "groq"} for {@code apiscope.llm.provider=groq}. */
    String provider();

    /** Default chat model when {@code apiscope.llm.chat-model} is unset. */
    String defaultChatModel();

    /** Default embedding model, or {@code null} if this provider has no embeddings API. */
    String defaultEmbeddingModel();

    /** Default endpoint base URL. */
    String defaultBaseUrl();

    /** API-key environment variable name, or {@code null} if no key is needed. */
    String apiKeyEnvVar();

    /** Dependency the host app must add for this provider's client library. */
    String dependency();

    /** Whether this provider can embed text at all. */
    default boolean supportsEmbedding() {
        return defaultEmbeddingModel() != null;
    }

    /** Whether an API key is required. */
    default boolean apiKeyRequired() {
        return apiKeyEnvVar() != null;
    }
}
