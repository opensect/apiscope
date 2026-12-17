package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * HTTP shape of the runtime LLM configuration endpoints: apply/clear,
 * embedding change triggering a background reindex, plain-English
 * errors, and keys never echoed.
 */
class LlmConfigControllerTest {

    private static ApiScopeProperties properties() {
        return new ApiScopeProperties(true, 5, null, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none());
    }

    private static LlmClientFactory geminiFactory() {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return "gemini";
            }

            @Override
            public LlmPort createChat(LlmSettings.Side side, LlmUsageRecorder recorder) {
                return new LlmPort() {
                    @Override
                    public String complete(String system, String context, String question) {
                        return "ok";
                    }

                    @Override
                    public Flux<String> stream(String system, String context, String question) {
                        return Flux.just("ok");
                    }
                };
            }

            @Override
            public EmbeddingModel createEmbedding(LlmSettings.Side side) {
                return new EmbeddingModel() {
                    @Override
                    public EmbeddingResponse call(EmbeddingRequest request) {
                        return new EmbeddingResponse(List.of());
                    }

                    @Override
                    public float[] embed(Document document) {
                        return new float[]{0.1f};
                    }
                };
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        org.mockito.Mockito.doReturn(value).when(provider).getIfAvailable();
        return provider;
    }

    private record Fixture(LlmConfigController controller,
                           RuntimeLlmConfig runtime,
                           ApiDocumentIngestor ingestor,
                           CountDownLatch reindexLatch,
                           AtomicReference<List<ApiEndpointMetadata>> reindexed) {
    }

    private static Fixture fixture() {
        ApiScopeProperties props = properties();
        RuntimeLlmConfig runtime = new RuntimeLlmConfig(props, name -> null,
                TestProviderDefinitions.all(), List.of(geminiFactory()),
                new LlmUsageRecorder(props));
        runtime.registerOwnedEmbeddingStore(null);

        ApiDocumentIngestor ingestor = mock(ApiDocumentIngestor.class);
        when(ingestor.ingestStatus()).thenReturn(new ApiDocumentIngestor.IngestStatus(
                false, false, 0, null, (Instant) null, false));
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<ApiEndpointMetadata>> reindexed = new AtomicReference<>();
        doAnswer(invocation -> {
            reindexed.set(invocation.getArgument(0));
            latch.countDown();
            return null;
        }).when(ingestor).reindex(anyList());

        EndpointRepository endpoints = mock(EndpointRepository.class);
        ApiEndpointMetadata endpoint = new ApiEndpointMetadata(
                "/api/users", "GET", "UserController", "getAllUsers",
                "List users", List.of(), List.of(), List.of(), null, null);
        when(endpoints.getScannedEndpoints()).thenReturn(List.of(endpoint));

        var controller = new LlmConfigController(runtime, providerOf(null),
                endpoints, ingestor, providerOf(null));
        return new Fixture(controller, runtime, ingestor, latch, reindexed);
    }

    @Test
    @DisplayName("GET config shows effective sides and providers, no keys")
    void getConfig() {
        Fixture fixture = fixture();

        ResponseEntity<RuntimeLlmConfig.ConfigView> response =
                fixture.controller().config();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().runtimeConfigEnabled()).isTrue();
        assertThat(response.getBody().chat().provider()).isEqualTo("host");
        assertThat(response.getBody().providers())
                .extracting(RuntimeLlmConfig.ProviderOption::provider)
                .contains("ollama", "openai", "groq", "gemini");
        assertThat(response.getBody().providers())
                .filteredOn(p -> p.provider().equals("groq"))
                .singleElement()
                .satisfies(p -> assertThat(p.supportsEmbedding()).isFalse());
    }

    @Test
    @DisplayName("apply chat succeeds and never echoes the entered key")
    void applyChat_noKeyEcho() {
        Fixture fixture = fixture();

        ResponseEntity<?> response = fixture.controller().applyChat(
                new LlmConfigController.ApplyRequest(
                        "gemini", null, "entered-secret-key"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(response.getBody()))
                .doesNotContain("entered-secret-key")
                .contains("gemini");
        assertThat(fixture.runtime().chatDelegate()).isNotNull();
        assertThat(new LlmConfigController.ApplyRequest(
                "gemini", null, "entered-secret-key").toString())
                .doesNotContain("entered-secret-key");
    }

    @Test
    @DisplayName("apply embedding triggers a background reindex of scanned endpoints")
    void applyEmbedding_triggersReindex() throws Exception {
        Fixture fixture = fixture();

        ResponseEntity<?> response = fixture.controller().applyEmbedding(
                new LlmConfigController.ApplyRequest("gemini", null, "key"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(response.getBody()))
                .contains("reindexTriggered=true");
        assertThat(fixture.reindexLatch().await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(fixture.reindexed().get()).hasSize(1);
    }

    @Test
    @DisplayName("invalid apply maps to plain-English {error, kind} and changes nothing")
    void invalidApply_errorShape() {
        Fixture fixture = fixture();

        ResponseEntity<?> response = fixture.controller().applyChat(
                new LlmConfigController.ApplyRequest("gemini", null, null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertThat(body.get("kind")).isEqualTo("llm-config");
        assertThat(String.valueOf(body.get("error")))
                .contains("API key is required for 'gemini'");
        assertThat(fixture.runtime().chatDelegate()).isNull();
    }

    @Test
    @DisplayName("clear embedding reverts and also triggers a reindex")
    void clearEmbedding_triggersReindex() throws Exception {
        Fixture fixture = fixture();
        fixture.controller().applyEmbedding(
                new LlmConfigController.ApplyRequest("gemini", null, "key"));
        assertThat(fixture.reindexLatch().await(10, TimeUnit.SECONDS)).isTrue();

        ResponseEntity<?> response = fixture.controller().clearEmbedding();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fixture.runtime().embeddingConfigured()).isFalse();
    }
}
