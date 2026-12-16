package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Provider definitions for selection-logic tests, mirroring the starter's
 * real ones. Using fakes here also proves the resolver depends only on the
 * {@link LlmProviderDefinition} abstraction; the real defaults are asserted
 * in the starter's context tests.
 */
final class TestProviderDefinitions {

    private TestProviderDefinitions() {}

    static List<LlmProviderDefinition> all() {
        return List.of(
                definition("ollama", "llama3.2", "nomic-embed-text",
                        "http://localhost:11434", null, "spring-ai-ollama"),
                definition("openai", "gpt-4o-mini", "text-embedding-3-small",
                        "https://api.openai.com/v1", "OPENAI_API_KEY", "spring-ai-openai"),
                definition("groq", "llama-3.3-70b-versatile", null,
                        "https://api.groq.com/openai/v1", "GROQ_API_KEY", "spring-ai-openai"),
                definition("gemini", "gemini-4-hydrogen", "gemini-embedding-001",
                        "https://generativelanguage.googleapis.com/v1beta/openai/",
                        "GEMINI_API_KEY", "spring-ai-openai"));
    }

    private static LlmProviderDefinition definition(String provider, String chatModel,
                                                    String embeddingModel, String baseUrl,
                                                    String envVar, String dependency) {
        return new LlmProviderDefinition() {
            @Override public String provider() { return provider; }
            @Override public String defaultChatModel() { return chatModel; }
            @Override public String defaultEmbeddingModel() { return embeddingModel; }
            @Override public String defaultBaseUrl() { return baseUrl; }
            @Override public String apiKeyEnvVar() { return envVar; }
            @Override public String dependency() { return dependency; }
        };
    }

    static ApiScopeProperties.Llm llm(String provider, String embeddingProvider,
                                         String apiKey, String embeddingApiKey,
                                         String chatModel, String embeddingModel,
                                         String baseUrl, String embeddingBaseUrl) {
        return new ApiScopeProperties.Llm(provider, embeddingProvider, apiKey,
                embeddingApiKey, chatModel, embeddingModel, baseUrl, embeddingBaseUrl);
    }

    static LlmSettings resolve(ApiScopeProperties.Llm llm, Map<String, String> env) {
        Function<String, String> lookup = env::get;
        return LlmSettings.resolve(llm, lookup, all());
    }

    static LlmSettings resolve(ApiScopeProperties.Llm llm) {
        return resolve(llm, Map.of());
    }
}
