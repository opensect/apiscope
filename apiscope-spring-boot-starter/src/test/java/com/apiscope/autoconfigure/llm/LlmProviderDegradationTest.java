package com.apiscope.autoconfigure.llm;

import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.port.LlmPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Missing-key / invalid-provider degradation: context always starts. */
class LlmProviderDegradationTest extends LlmProviderTestSupport {

    @Test
    @DisplayName("gemini without key: context starts, no beans, info explains missing key")
    void gemini_withoutKey_degradesGracefully() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=gemini",
                        "GEMINI_API_KEY=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(LlmPort.class);
                    assertThat(context).doesNotHaveBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().provider()).isEqualTo("gemini");
                    assertThat(info.chat().model()).isEqualTo("gemini-4-hydrogen");
                    assertThat(info.chat().apiKeyRequired()).isTrue();
                    assertThat(info.chat().apiKeyConfigured()).isFalse();
                    assertThat(info.embedding().provider()).isEqualTo("gemini");
                    assertThat(info.embedding().apiKeyConfigured()).isFalse();
                });
    }

    @Test
    @DisplayName("chat configured but embedding key missing: chat bean only")
    void chatConfigured_embeddingKeyMissing() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=groq",
                        "apiscope.llm.api-key=test-groq-key",
                        "apiscope.llm.embedding-provider=openai",
                        "OPENAI_API_KEY=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).doesNotHaveBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.chat().provider()).isEqualTo("groq");
                    assertThat(info.embedding().provider()).isEqualTo("openai");
                    assertThat(info.embedding().apiKeyRequired()).isTrue();
                    assertThat(info.embedding().apiKeyConfigured()).isFalse();
                });
    }

    @Test
    @DisplayName("invalid provider: context starts, no beans, info reports host")
    void invalidProvider_degradesGracefully() {
        runner.withPropertyValues("apiscope.llm.provider=banana")
                .run(context -> {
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
    @DisplayName("embedding-provider=groq: chat works, no embedding bean")
    void groqEmbedding_registersNoEmbeddingBean() {
        runner.withPropertyValues(
                        "apiscope.llm.provider=groq",
                        "apiscope.llm.api-key=test-groq-key",
                        "apiscope.llm.embedding-provider=groq")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LlmPort.class);
                    assertThat(context).doesNotHaveBean(ApiscopeEmbeddingModel.class);
                    LlmProviderInfo info = context.getBean(LlmProviderInfo.class);
                    assertThat(info.embedding().provider()).isEqualTo("groq");
                    assertThat(info.embedding().model()).isNull();
                });
    }

    @Test
    @DisplayName("apiscope.enabled=false registers no provider beans or info")
    void disabled_registersNothing() {
        runner.withPropertyValues(
                        "apiscope.enabled=false",
                        "apiscope.llm.provider=groq",
                        "apiscope.llm.api-key=test-groq-key")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(LlmPort.class);
                    assertThat(context).doesNotHaveBean(ApiscopeEmbeddingModel.class);
                    assertThat(context).doesNotHaveBean(LlmProviderInfo.class);
                });
    }
}
