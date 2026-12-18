package com.apiscope.core.llm.models;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.LlmProviderDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Model-catalogue resolution: provider/key/base-URL selection, sorting,
 * configured marking, and plain-English failures. Catalogues are fakes at
 * the boundary; no network.
 */
class LlmModelCatalogServiceTest {

    private static LlmProviderDefinition definition(String provider, String chatModel,
                                                    String embeddingModel, String baseUrl,
                                                    String envVar) {
        return new LlmProviderDefinition() {
            @Override public String provider() { return provider; }
            @Override public String defaultChatModel() { return chatModel; }
            @Override public String defaultEmbeddingModel() { return embeddingModel; }
            @Override public String defaultBaseUrl() { return baseUrl; }
            @Override public String apiKeyEnvVar() { return envVar; }
            @Override public String dependency() { return "test-dep"; }
        };
    }

    private static final List<LlmProviderDefinition> DEFINITIONS = List.of(
            definition("ollama", "llama3.2", "nomic-embed-text",
                    "http://localhost:11434", null),
            definition("gemini", "gemini-4-hydrogen", "gemini-embedding-001",
                    "https://generativelanguage.googleapis.com/v1beta/openai/",
                    "GEMINI_API_KEY"));

    private static LlmModelInfo model(String id, boolean chat, boolean embedding) {
        return new LlmModelInfo(id, id, null, null, null, List.of(),
                chat, embedding, false, false);
    }

    private static LlmModelCatalog catalog(String provider, List<LlmModelInfo> models,
                                           AtomicReference<ModelCatalogRequest> captured) {
        return new LlmModelCatalog() {
            @Override public String provider() { return provider; }
            @Override public List<LlmModelInfo> listModels(ModelCatalogRequest request) {
                if (captured != null) captured.set(request);
                return models;
            }
        };
    }

    private static ApiScopeProperties properties(ApiScopeProperties.Llm llm) {
        return new ApiScopeProperties(true, 5, null, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null, llm);
    }

    private static ApiScopeProperties.Llm llm(String provider, String apiKey) {
        return new ApiScopeProperties.Llm(provider, null, apiKey, null,
                null, null, null, null);
    }

    @Test
    @DisplayName("selected provider: env key + configured base URL used, models sorted and marked")
    void selectedProvider_sortsAndMarksConfigured() {
        AtomicReference<ModelCatalogRequest> captured = new AtomicReference<>();
        var service = new LlmModelCatalogService(
                properties(llm("gemini", null)),
                new MockEnvironment().withProperty("GEMINI_API_KEY", "env-key"),
                DEFINITIONS,
                List.of(catalog("gemini", List.of(
                        model("gemini-embedding-001", false, true),
                        model("zeta-chat", true, false),
                        model("gemini-4-hydrogen", true, false),
                        model("aqa", false, false)), captured)));

        LlmModelsResponse response = service.listModels(null);

        assertThat(response.provider()).isEqualTo("gemini");
        assertThat(response.configuredChatModel()).isEqualTo("gemini-4-hydrogen");
        assertThat(response.configuredEmbeddingModel()).isEqualTo("gemini-embedding-001");
        assertThat(response.models()).extracting(LlmModelInfo::id)
                .containsExactly("gemini-4-hydrogen", "zeta-chat",
                        "gemini-embedding-001", "aqa");
        assertThat(response.models().get(0).configuredChat()).isTrue();
        assertThat(response.models().get(2).configuredEmbedding()).isTrue();
        assertThat(captured.get().apiKey()).isEqualTo("env-key");
        assertThat(captured.get().baseUrl())
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai/");
        assertThat(captured.get().timeoutSeconds()).isEqualTo(10);
        assertThat(captured.get().pageSize()).isEqualTo(100);
        assertThat(captured.get().toString()).doesNotContain("env-key");
    }

    @Test
    @DisplayName("non-selected provider can be listed with only its env key set")
    void nonSelectedProvider_usesEnvKeyAndDefaults() {
        AtomicReference<ModelCatalogRequest> captured = new AtomicReference<>();
        var service = new LlmModelCatalogService(
                properties(ApiScopeProperties.Llm.none()),
                new MockEnvironment().withProperty("GEMINI_API_KEY", "env-key"),
                DEFINITIONS,
                List.of(catalog("gemini",
                        List.of(model("gemini-4-hydrogen", true, false)), captured)));

        LlmModelsResponse response = service.listModels(" Gemini ");

        assertThat(response.provider()).isEqualTo("gemini");
        assertThat(response.configuredChatModel()).isNull();
        assertThat(response.configuredEmbeddingModel()).isNull();
        assertThat(response.models().get(0).configuredChat()).isFalse();
        assertThat(captured.get().apiKey()).isEqualTo("env-key");
    }

    @Test
    @DisplayName("missing key fails plainly naming the env var, catalogue never called")
    void missingKey_failsNamingEnvVar() {
        AtomicReference<ModelCatalogRequest> captured = new AtomicReference<>();
        var service = new LlmModelCatalogService(
                properties(llm("gemini", null)), new MockEnvironment(),
                DEFINITIONS,
                List.of(catalog("gemini", List.of(), captured)));

        assertThatThrownBy(() -> service.listModels("gemini"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("GEMINI_API_KEY")
                .extracting(ex -> ((ModelCatalogException) ex).kind())
                .isEqualTo(ModelCatalogException.Kind.NOT_CONFIGURED);
        assertThat(captured.get()).isNull();
    }

    @Test
    @DisplayName("unknown provider and no-provider-selected both explain the fix")
    void unknownAndUnselected_explainFix() {
        var service = new LlmModelCatalogService(
                properties(ApiScopeProperties.Llm.none()), new MockEnvironment(),
                DEFINITIONS, List.of());

        assertThatThrownBy(() -> service.listModels("banana"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("banana")
                .hasMessageContaining("ollama, gemini");
        assertThatThrownBy(() -> service.listModels(null))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("apiscope.llm.provider");
    }

    @Test
    @DisplayName("provider without a catalogue (no starter) reports unavailable, not empty")
    void missingCatalogue_reportsUnavailable() {
        var service = new LlmModelCatalogService(
                properties(llm("ollama", null)), new MockEnvironment(),
                DEFINITIONS, List.of());

        assertThatThrownBy(() -> service.listModels("ollama"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("starter");
    }

    @Test
    @DisplayName("keyless provider (Ollama) lists without any key configured")
    void ollama_needsNoKey() {
        AtomicReference<ModelCatalogRequest> captured = new AtomicReference<>();
        var service = new LlmModelCatalogService(
                properties(llm("ollama", null)), new MockEnvironment(),
                DEFINITIONS,
                List.of(catalog("ollama",
                        List.of(model("llama3.2", true, false)), captured)));

        LlmModelsResponse response = service.listModels("ollama");

        assertThat(response.models()).hasSize(1);
        assertThat(response.models().get(0).configuredChat()).isTrue();
        assertThat(captured.get().apiKey()).isNull();
        assertThat(captured.get().baseUrl()).isEqualTo("http://localhost:11434");
    }

    @Test
    @DisplayName("configured model marking ignores :latest and models/ prefix")
    void configuredMarkingNormalisesModelNames() {
        var captured = new AtomicReference<ModelCatalogRequest>();
        LlmModelCatalogService service = new LlmModelCatalogService(
                properties(new ApiScopeProperties.Llm("ollama", null, null, null,
                        "llama3.2", null, null, null)),
                new MockEnvironment(), DEFINITIONS,
                List.of(catalog("ollama",
                        List.of(model("llama3.2:latest", true, false)), captured)));

        var response = service.listModels(null);

        assertThat(response.models().get(0).configuredChat()).isTrue();
        assertThat(LlmModelCatalogService.sameModel(
                "models/gemini-embedding-001", "gemini-embedding-001")).isTrue();
        assertThat(LlmModelCatalogService.sameModel(
                "llama3.2", "llama3.2:8b")).isFalse();
    }

    @Test
    @DisplayName("apiscope.llm.api-key honoured for a non-selected provider")
    void apiKeyPropertyHonouredForNonSelectedProvider() {
        var captured = new AtomicReference<ModelCatalogRequest>();
        LlmModelCatalogService service = new LlmModelCatalogService(
                properties(llm("ollama", "property-key")),
                new MockEnvironment(), DEFINITIONS,
                List.of(catalog("gemini",
                        List.of(model("gemini-4-hydrogen", true, false)), captured)));

        service.listModels("gemini");

        assertThat(captured.get().apiKey()).isEqualTo("property-key");
    }

    @Test
    @DisplayName("entered key (not yet saved) is used for the listing call")
    void enteredKeyUsedForListing() {
        var captured = new AtomicReference<ModelCatalogRequest>();
        LlmModelCatalogService service = new LlmModelCatalogService(
                properties(llm(null, null)), new MockEnvironment(), DEFINITIONS,
                List.of(catalog("gemini",
                        List.of(model("gemini-4-hydrogen", true, false)), captured)));

        var response = service.listModels("gemini", "entered-secret-key");

        assertThat(captured.get().apiKey()).isEqualTo("entered-secret-key");
        assertThat(captured.get().toString()).doesNotContain("entered-secret-key");
        assertThat(response.models()).hasSize(1);
        assertThat(response.toString()).doesNotContain("entered-secret-key");
    }

    @Test
    @DisplayName("null catalogue result and null model ids do not NPE")
    void nullCatalogueAndModelsGuarded() {
        LlmModelCatalog nullCatalog = new LlmModelCatalog() {
            @Override public String provider() { return "ollama"; }
            @Override public List<LlmModelInfo> listModels(ModelCatalogRequest r) {
                return null;
            }
        };
        LlmModelCatalogService service = new LlmModelCatalogService(
                properties(llm("ollama", null)), new MockEnvironment(),
                DEFINITIONS, List.of(nullCatalog));
        assertThat(service.listModels(null).models()).isEmpty();

        var captured = new AtomicReference<ModelCatalogRequest>();
        LlmModelCatalogService withNullId = new LlmModelCatalogService(
                properties(llm("ollama", null)), new MockEnvironment(),
                DEFINITIONS,
                List.of(catalog("ollama", java.util.Arrays.asList(
                        model(null, true, false),
                        model("llama3.2", true, false)), captured)));
        assertThat(withNullId.listModels(null).models()).hasSize(1);
    }

}
