package com.apiscope.core.infrastructure;

import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Adapter from APIScope's {@link LlmPort} to Spring AI's {@link ChatClient}.
 * Records usage counters (requests, successes/errors, provider-reported
 * tokens) under the provider/model labels it was constructed with; the
 * labels are display identity only and never contain keys. When no
 * recorder is supplied, calls work exactly as before with no counting.
 */
@Component
@ConditionalOnBean(ChatClient.Builder.class)
public class LlmAdapter implements LlmPort {

    private final ChatClient chatClient;
    private final LlmUsageRecorder usageRecorder;
    private final String providerLabel;
    private final String modelLabel;

    public LlmAdapter(ChatClient.Builder chatClientBuilder) {
        this(chatClientBuilder.build(), null, "host", null);
    }

    /**
     * Adapter over a chat model APIScope constructed for an explicitly
     * selected provider ({@code apiscope.llm.provider}). The model is not
     * registered as a {@code ChatModel} bean, so host wiring is untouched.
     */
    public LlmAdapter(ChatModel chatModel) {
        this(ChatClient.builder(chatModel).build(), null, "host", null);
    }

    /** Host-provided chat client with usage labels. */
    public LlmAdapter(ChatClient.Builder chatClientBuilder,
                      LlmUsageRecorder usageRecorder,
                      String providerLabel, String modelLabel) {
        this(chatClientBuilder.build(), usageRecorder, providerLabel, modelLabel);
    }

    /** Provider-constructed chat model with usage labels. */
    public LlmAdapter(ChatModel chatModel, LlmUsageRecorder usageRecorder,
                      String providerLabel, String modelLabel) {
        this(ChatClient.builder(chatModel).build(), usageRecorder,
                providerLabel, modelLabel);
    }

    private LlmAdapter(ChatClient chatClient, LlmUsageRecorder usageRecorder,
                       String providerLabel, String modelLabel) {
        this.chatClient = chatClient;
        this.usageRecorder = usageRecorder;
        this.providerLabel = providerLabel;
        this.modelLabel = modelLabel;
    }

    @Override
    public String complete(String systemPromptTemplate, String context, String question) {
        try {
            ChatResponse response = chatClient.prompt()
                    .system(s -> s.text(systemPromptTemplate).param("context", context))
                    .user(question)
                    .call()
                    .chatResponse();
            recordSuccess(response);
            String result = response == null || response.getResult() == null
                    || response.getResult().getOutput() == null
                    ? null : response.getResult().getOutput().getText();
            return result != null ? result : "";
        } catch (RuntimeException ex) {
            recordError();
            throw ex;
        }
    }

    @Override
    public Flux<String> stream(String systemPromptTemplate, String context, String question) {
        // chatResponse() (not content()) so the final chunk's usage
        // metadata can be counted; tokens are mapped out exactly as
        // before, and usage is recorded once when the stream completes
        // (or as an error when it fails). Cancellation records nothing:
        // the provider may or may not have billed it.
        AtomicReference<ChatResponse> lastResponse = new AtomicReference<>();
        return chatClient.prompt()
                .system(s -> s.text(systemPromptTemplate).param("context", context))
                .user(question)
                .stream()
                .chatResponse()
                .doOnNext(response -> {
                    if (response != null && response.getMetadata() != null
                            && response.getMetadata().getUsage() != null) {
                        lastResponse.set(response);
                    }
                })
                .map(response -> response == null || response.getResult() == null
                        || response.getResult().getOutput() == null
                        ? "" : nullToEmpty(response.getResult().getOutput().getText()))
                .filter(token -> !token.isEmpty())
                .doOnComplete(() -> recordSuccess(lastResponse.get()))
                .doOnError(ex -> recordError());
    }

    private void recordSuccess(ChatResponse response) {
        if (usageRecorder == null) return;
        Usage usage = response == null || response.getMetadata() == null
                ? null : response.getMetadata().getUsage();
        usageRecorder.recordSuccess(providerLabel, modelLabel, "chat",
                usage == null ? null : new LlmUsageRecorder.Tokens(
                        toLong(usage.getPromptTokens()),
                        toLong(usage.getCompletionTokens()),
                        toLong(usage.getTotalTokens())));
    }

    private void recordError() {
        if (usageRecorder != null) {
            usageRecorder.recordError(providerLabel, modelLabel, "chat");
        }
    }

    private static Long toLong(Integer value) {
        return value == null ? null : value.longValue();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
