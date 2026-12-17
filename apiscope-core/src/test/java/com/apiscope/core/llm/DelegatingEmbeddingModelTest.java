package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Delegating embedding model: runtime delegate swap, plain-English
 * failure with no delegate, and usage counting per entry point.
 */
class DelegatingEmbeddingModelTest {

    private static LlmUsageRecorder recorder() {
        return new LlmUsageRecorder(new ApiScopeProperties(true, 5, null,
                "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none()));
    }

    private static EmbeddingModel stub(float value, Integer promptTokens) {
        return new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                var metadata = new EmbeddingResponseMetadata("stub-model",
                        promptTokens == null ? null
                                : new DefaultUsage(promptTokens, 0));
                return new EmbeddingResponse(
                        List.of(new Embedding(new float[]{value}, 0)), metadata);
            }

            @Override
            public float[] embed(Document document) {
                return new float[]{value};
            }

            @Override
            public int dimensions() {
                return 1;
            }
        };
    }

    @Test
    @DisplayName("delegate can be swapped at runtime without rebuilding the holder")
    void delegateSwap() {
        AtomicReference<EmbeddingModel> delegate =
                new AtomicReference<>(stub(0.1f, null));
        var model = new DelegatingEmbeddingModel(delegate::get,
                () -> new DelegatingEmbeddingModel.Labels("ollama", "nomic-embed-text"),
                recorder());

        assertThat(model.embed(new Document("hello"))).containsExactly(0.1f);
        delegate.set(stub(0.9f, null));
        assertThat(model.embed(new Document("hello"))).containsExactly(0.9f);
        assertThat(model.hasDelegate()).isTrue();
    }

    @Test
    @DisplayName("no delegate: plain-English failure, dimensions unknown (0)")
    void noDelegate_plainFailure() {
        var model = new DelegatingEmbeddingModel(() -> null,
                () -> new DelegatingEmbeddingModel.Labels("host", null), recorder());

        assertThat(model.hasDelegate()).isFalse();
        assertThat(model.dimensions()).isZero();
        assertThatThrownBy(() -> model.embed(new Document("hello")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No embedding model is configured")
                .hasMessageContaining("LLM settings");
        assertThatThrownBy(() -> model.embed("query"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("usage: call() records reported tokens, embed(Document) requests only")
    void usageCounting() {
        LlmUsageRecorder recorder = recorder();
        var model = new DelegatingEmbeddingModel(
                () -> stub(0.5f, 42),
                () -> new DelegatingEmbeddingModel.Labels("gemini", "gemini-embedding-001"),
                recorder);

        model.embed("a query");            // routes through call()
        model.embed(new Document("doc"));  // per-document path, no token data

        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.provider()).isEqualTo("gemini");
        assertThat(entry.capability()).isEqualTo("embedding");
        assertThat(entry.requests()).isEqualTo(2);
        assertThat(entry.successes()).isEqualTo(2);
        assertThat(entry.tokenReports()).isEqualTo(1);
        assertThat(entry.promptTokens()).isEqualTo(42);
    }

    @Test
    @DisplayName("delegate failure counts as an error and propagates")
    void failureCountsError() {
        LlmUsageRecorder recorder = recorder();
        EmbeddingModel failing = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new IllegalStateException("provider down");
            }

            @Override
            public float[] embed(Document document) {
                throw new IllegalStateException("provider down");
            }
        };
        var model = new DelegatingEmbeddingModel(() -> failing,
                () -> new DelegatingEmbeddingModel.Labels("gemini", "m"), recorder);

        assertThatThrownBy(() -> model.embed(new Document("doc")))
                .isInstanceOf(IllegalStateException.class);

        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.requests()).isEqualTo(1);
        assertThat(entry.errors()).isEqualTo(1);
    }
}
