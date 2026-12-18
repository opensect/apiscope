package com.apiscope.core.infrastructure;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Usage accounting in the chat adapter: blocking calls, streaming final
 * usage, and error counting — from stubbed provider responses.
 */
class LlmAdapterUsageTest {

    private static LlmUsageRecorder recorder() {
        return new LlmUsageRecorder(new ApiScopeProperties(true, 5, null,
                "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none()));
    }

    private static ChatResponse response(String text, Integer prompt, Integer completion) {
        var metadata = ChatResponseMetadata.builder()
                .usage(prompt == null && completion == null
                        ? null : new DefaultUsage(prompt, completion))
                .build();
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(text))), metadata);
    }

    private static ChatModel stubModel(ChatResponse callResponse,
                                       List<ChatResponse> streamResponses) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                if (callResponse == null) {
                    throw new IllegalStateException("provider down");
                }
                return callResponse;
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return streamResponses == null
                        ? Flux.error(new IllegalStateException("provider down"))
                        : Flux.fromIterable(streamResponses);
            }
        };
    }

    @Test
    @DisplayName("blocking call records reported tokens under provider/model labels")
    void complete_recordsUsage() {
        LlmUsageRecorder recorder = recorder();
        var adapter = new LlmAdapter(
                stubModel(response("hello", 120, 30), null),
                recorder, "gemini", "gemini-4-hydrogen");

        String answer = adapter.complete("sys {context}", "ctx", "q");

        assertThat(answer).isEqualTo("hello");
        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.provider()).isEqualTo("gemini");
        assertThat(entry.model()).isEqualTo("gemini-4-hydrogen");
        assertThat(entry.capability()).isEqualTo("chat");
        assertThat(entry.requests()).isEqualTo(1);
        assertThat(entry.successes()).isEqualTo(1);
        assertThat(entry.promptTokens()).isEqualTo(120);
        assertThat(entry.completionTokens()).isEqualTo(30);
        assertThat(entry.totalTokens()).isEqualTo(150);
    }

    @Test
    @DisplayName("streaming records the final usage once, tokens still flow")
    void stream_recordsFinalUsageOnce() {
        LlmUsageRecorder recorder = recorder();
        var adapter = new LlmAdapter(
                stubModel(null, List.of(
                        response("Hel", null, null),
                        response("lo", 200, 40))),
                recorder, "ollama", "llama3.2");

        List<String> tokens = adapter.stream("sys {context}", "ctx", "q")
                .collectList().block();

        assertThat(tokens).containsExactly("Hel", "lo");
        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.requests()).isEqualTo(1);
        assertThat(entry.successes()).isEqualTo(1);
        assertThat(entry.promptTokens()).isEqualTo(200);
        assertThat(entry.totalTokens()).isEqualTo(240);
    }

    @Test
    @DisplayName("provider without usage metadata: requests counted, tokens unavailable")
    void noUsageMetadata_tokensUnavailable() {
        LlmUsageRecorder recorder = recorder();
        var adapter = new LlmAdapter(
                stubModel(response("hi", null, null), null),
                recorder, "ollama", "llama3.2");

        adapter.complete("sys {context}", "ctx", "q");

        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.requests()).isEqualTo(1);
        assertThat(entry.tokenReports()).isZero();
        assertThat(entry.totalTokens()).isNull();
    }

    @Test
    @DisplayName("failures count as errors in both blocking and streaming calls")
    void failures_countErrors() {
        LlmUsageRecorder recorder = recorder();
        var adapter = new LlmAdapter(stubModel(null, null),
                recorder, "gemini", "gemini-4-hydrogen");

        assertThatThrownBy(() -> adapter.complete("sys {context}", "ctx", "q"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> adapter.stream("sys {context}", "ctx", "q")
                .collectList().block())
                .isInstanceOf(IllegalStateException.class);

        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.requests()).isEqualTo(2);
        assertThat(entry.errors()).isEqualTo(2);
        assertThat(entry.successes()).isZero();
    }
}
