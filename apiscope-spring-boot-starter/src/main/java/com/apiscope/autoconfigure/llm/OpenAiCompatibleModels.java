package com.apiscope.autoconfigure.llm;

import com.apiscope.core.infrastructure.LlmAdapter;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.port.LlmPort;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;

/**
 * Shared construction for providers reached through an OpenAI-compatible
 * endpoint (OpenAI itself, Groq, Gemini). Each provider still has its own
 * configuration file deciding activation, defaults, and documentation; this
 * helper only avoids triplicating Spring AI's OpenAI client wiring.
 *
 * <p>Models are never registered as {@code ChatModel}/{@code EmbeddingModel}
 * beans: chat is exposed as APIScope's {@link LlmPort} and embedding as an
 * {@link ApiscopeEmbeddingModel} holder, so host wiring by type can never
 * become ambiguous.</p>
 */
final class OpenAiCompatibleModels {

    private OpenAiCompatibleModels() {}

    static LlmPort chatLlmPort(LlmSettings.Side side) {
        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(openAiApi(side))
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(side.model())
                        .build())
                .build();
        return new LlmAdapter(chatModel);
    }

    static ApiscopeEmbeddingModel embeddingModel(LlmSettings.Side side) {
        OpenAiEmbeddingModel embeddingModel = new OpenAiEmbeddingModel(
                openAiApi(side),
                MetadataMode.EMBED,
                OpenAiEmbeddingOptions.builder()
                        .model(side.model())
                        .build());
        return new ApiscopeEmbeddingModel(embeddingModel);
    }

    /**
     * Builds the API client for an OpenAI-SDK-style base URL (ending in
     * {@code /v1}, {@code /openai}, …). Spring AI's {@link OpenAiApi}
     * appends its completions/embeddings paths to the base URL, and its
     * defaults already contain {@code /v1} — so versioned base URLs get
     * {@code /chat/completions} + {@code /embeddings}, while a bare host
     * base URL (e.g. {@code https://api.openai.com}) keeps the
     * {@code /v1/...} defaults. Without this, Groq/Gemini URLs would
     * double the version segment and every call would 404.
     */
    static OpenAiApi openAiApi(LlmSettings.Side side) {
        String baseUrl = side.baseUrl().replaceAll("/+$", "");
        boolean versioned = baseUrl.endsWith("/v1")
                || baseUrl.endsWith("/openai")
                || baseUrl.contains("/v1beta/openai");
        return OpenAiApi.builder()
                .baseUrl(baseUrl)
                .apiKey(side.apiKey())
                .completionsPath(versioned ? "/chat/completions" : "/v1/chat/completions")
                .embeddingsPath(versioned ? "/embeddings" : "/v1/embeddings")
                .build();
    }
}
