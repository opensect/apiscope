package com.apiscope.core.chat;

import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.port.VectorStorePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.util.List;

import static com.apiscope.core.chat.ChatServiceTestSupport.RELEVANT_SCORE;
import static com.apiscope.core.chat.ChatServiceTestSupport.document;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiScopeChatServiceStreamTest {

    @Mock private VectorStorePort vectorStorePort;
    @Mock private LlmPort llmPort;

    private ApiScopeChatService service;

    @BeforeEach
    void setUp() {
        service = ChatServiceTestSupport.service(vectorStorePort, llmPort);
    }

    /** Relevant retrieval hit, so streaming reaches the LLM. */
    private void stubRelevantUsersEndpoint() {
        when(vectorStorePort.findRelevantDocuments(anyString(), anyInt()))
                .thenReturn(List.of(document("GET", "/api/users", RELEVANT_SCORE)));
    }

    @Test
    @DisplayName("streamAnswer() emits tokens from the LLM flux")
    void streamAnswer_emitsTokensFromLlm() {
        stubRelevantUsersEndpoint();
        when(llmPort.stream(anyString(), anyString(), anyString()))
                .thenReturn(Flux.just("Use ", "GET ", "/api/users"));

        StepVerifier.create(service.streamAnswer(new ChatRequest("How do I list users?")))
                .expectNext("Use ")
                .expectNext("GET ")
                .expectNext("/api/users")
                .verifyComplete();
    }

    @Test
    @DisplayName("streamEvents() emits an error event with kind when the LLM fails")
    void streamEvents_errorEventWithKind_whenLlmFails() {
        stubRelevantUsersEndpoint();
        when(llmPort.stream(anyString(), anyString(), anyString()))
                .thenReturn(Flux.error(new RuntimeException("Ollama unavailable")));

        StepVerifier.create(service.streamEvents(new ChatRequest("How do I list users?")))
                .expectNextMatches(event -> "sources".equals(event.type()))
                .expectNextMatches(event -> "error".equals(event.type())
                        && event.data().contains("\"kind\":\"llm-error\"")
                        && event.data().contains("AI model could not answer")
                        && !event.data().contains("Ollama unavailable"))
                .verifyComplete();
    }

    @Test
    @DisplayName("streamAnswer() completes when LLM returns empty flux")
    void streamAnswer_completesEmpty_whenLlmReturnsEmpty() {
        stubRelevantUsersEndpoint();
        when(llmPort.stream(anyString(), anyString(), anyString())).thenReturn(Flux.empty());

        StepVerifier.create(service.streamAnswer(new ChatRequest("How do I list users?")))
                .verifyComplete();
    }

    @Test
    @DisplayName("streamEvents() emits sources before the first token")
    void streamEvents_emitsSourcesFirst() {
        stubRelevantUsersEndpoint();
        when(llmPort.stream(anyString(), anyString(), anyString()))
                .thenReturn(Flux.just("Use GET /api/users"));

        StepVerifier.create(service.streamEvents(new ChatRequest("How do I list users?")))
                .expectNextMatches(event -> "sources".equals(event.type())
                        && event.data().contains("\"method\":\"GET\"")
                        && event.data().contains("/api/users"))
                .expectNextMatches(event -> "token".equals(event.type()))
                .verifyComplete();
    }
}
