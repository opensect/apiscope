package com.apiscope.autoconfigure.llm;

import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.port.LlmPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Provider selection and pairing wiring. */
class LlmProviderSelectionTest extends LlmProviderTestSupport {

    @Test
    @DisplayName("no provider selected: no APIScope LLM/embedding beans, info reports host")
    void noProvider_registersNothingAndReportsHost() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(LlmPort.class);
            assertThat(context).doesNotHaveBean(ApiscopeEmbeddingModel.class);
            LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
            assertThat(info.chat().provider()).isEqualTo("host");
            assertThat(info.chat().model()).isNull();
            assertThat(info.embedding().provider()).isEqualTo("host");
        });
    }

    @Test
    @DisplayName("groq chat pairs with ollama embedding by default")
    void groqChat_pairsWithOllamaEmbedding() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=groq",
                        "apiscope.llm.api-key=test-groq-key")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).hasSingleBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().provider()).isEqualTo("groq");
                    assertThat(info.chat().model()).isEqualTo("llama-3.3-70b-versatile");
                    assertThat(info.chat().apiKeyRequired()).isTrue();
                    assertThat(info.chat().apiKeyConfigured()).isTrue();
                    assertThat(info.embedding().provider()).isEqualTo("ollama");
                    assertThat(info.embedding().model()).isEqualTo("nomic-embed-text");
                    assertThat(info.embedding().apiKeyRequired()).isFalse();
                });
    }

    @Test
    @DisplayName("groq chat with gemini embedding override")
    void groqChat_withGeminiEmbedding() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=groq",
                        "apiscope.llm.api-key=test-groq-key",
                        "apiscope.llm.embedding-provider=gemini",
                        "apiscope.llm.embedding-api-key=test-gemini-key")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).hasSingleBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.embedding().provider()).isEqualTo("gemini");
                    assertThat(info.embedding().model()).isEqualTo("gemini-embedding-001");
                    assertThat(info.embedding().apiKeyConfigured()).isTrue();
                });
    }

    @Test
    @DisplayName("gemini with key from environment variable")
    void gemini_withEnvKey() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=gemini",
                        "GEMINI_API_KEY=test-gemini-key")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).hasSingleBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().provider()).isEqualTo("gemini");
                    assertThat(info.chat().model()).isEqualTo("gemini-4-hydrogen");
                    assertThat(info.chat().apiKeyConfigured()).isTrue();
                    assertThat(info.embedding().provider()).isEqualTo("gemini");
                    assertThat(info.embedding().apiKeyConfigured()).isTrue();
                });
    }

    @Test
    @DisplayName("openai provider with key registers chat and embedding")
    void openai_withKey() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=openai",
                        "apiscope.llm.api-key=test-openai-key")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).hasSingleBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().model()).isEqualTo("gpt-4o-mini");
                    assertThat(info.embedding().model())
                            .isEqualTo("text-embedding-3-small");
                });
    }

    @Test
    @DisplayName("explicit ollama provider needs no key")
    void ollama_explicit() {
        runner.withPropertyValues("apiscope.llm.provider=ollama")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).hasSingleBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().provider()).isEqualTo("ollama");
                    assertThat(info.chat().model()).isEqualTo("llama3.2");
                    assertThat(info.chat().apiKeyRequired()).isFalse();
                    assertThat(info.embedding().model()).isEqualTo("nomic-embed-text");
                });
    }

}
