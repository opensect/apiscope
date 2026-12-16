package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OpenAI/Groq/Ollama catalogues: endpoint + auth header shape and
 * capability inference from each provider's payload. Fake transport only.
 */
class ProviderModelCatalogsTest {

    private record Call(String url, Map<String, String> headers) {}

    private static ModelCatalogHttp fake(String body, AtomicReference<Call> captured) {
        return (url, headers, timeout, label) -> {
            captured.set(new Call(url, headers));
            return body;
        };
    }

    @Test
    @DisplayName("Groq lists via OpenAI-compatible /models with Bearer key, chat capability")
    void groq_listsChatModels() {
        AtomicReference<Call> captured = new AtomicReference<>();
        var catalog = new GroqModelCatalog(fake(
                "{\"data\":[{\"id\":\"llama-3.3-70b-versatile\"},{\"id\":\"\"},{}]}",
                captured));

        List<LlmModelInfo> models = catalog.listModels(new ModelCatalogRequest(
                "https://api.groq.com/openai/v1/", "groq-key", 10, 100));

        assertThat(captured.get().url())
                .isEqualTo("https://api.groq.com/openai/v1/models");
        assertThat(captured.get().headers())
                .containsEntry("Authorization", "Bearer groq-key");
        assertThat(models).hasSize(1);
        assertThat(models.get(0).id()).isEqualTo("llama-3.3-70b-versatile");
        assertThat(models.get(0).chat()).isTrue();
        assertThat(models.get(0).inputTokenLimit()).isNull();
    }

    @Test
    @DisplayName("OpenAI embedding ids are marked embedding, chat ids chat")
    void openAi_capabilityFromId() {
        AtomicReference<Call> captured = new AtomicReference<>();
        var catalog = new OpenAiModelCatalog(fake(
                "{\"data\":[{\"id\":\"gpt-4o-mini\"},"
                        + "{\"id\":\"text-embedding-3-small\"}]}", captured));

        List<LlmModelInfo> models = catalog.listModels(new ModelCatalogRequest(
                "https://api.openai.com/v1", "openai-key", 10, 100));

        assertThat(models.get(0).chat()).isTrue();
        assertThat(models.get(0).embedding()).isFalse();
        assertThat(models.get(1).chat()).isFalse();
        assertThat(models.get(1).embedding()).isTrue();
    }

    @Test
    @DisplayName("Ollama lists installed models from /api/tags without a key")
    void ollama_listsInstalledModels() {
        AtomicReference<Call> captured = new AtomicReference<>();
        var catalog = new OllamaModelCatalog(fake(
                "{\"models\":["
                        + "{\"name\":\"llama3.2:latest\",\"details\":{"
                        + "\"family\":\"llama\",\"parameter_size\":\"3.2B\","
                        + "\"quantization_level\":\"Q4_K_M\"}},"
                        + "{\"name\":\"nomic-embed-text:latest\",\"details\":{}}]}",
                captured));

        List<LlmModelInfo> models = catalog.listModels(new ModelCatalogRequest(
                "http://localhost:11434/", null, 10, 100));

        assertThat(captured.get().url()).isEqualTo("http://localhost:11434/api/tags");
        assertThat(captured.get().headers()).isEmpty();
        assertThat(models).hasSize(2);
        assertThat(models.get(0).chat()).isTrue();
        assertThat(models.get(0).description()).isEqualTo("llama · 3.2B · Q4_K_M");
        assertThat(models.get(1).embedding()).isTrue();
        assertThat(models.get(1).description()).isNull();
    }
}
