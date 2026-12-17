package com.apiscope.core.chat;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.model.ChatStreamEvent;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.port.VectorStorePort;
import com.apiscope.core.retrieval.QueryExpander;
import com.apiscope.core.retrieval.RetrievalService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.apiscope.core.chat.ChatServiceTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Chat behaviour gaps: source attachment, history-driven follow-up
 * retrieval, no-LLM states, streaming error ordering, prompt selection,
 * and sources-JSON escaping.
 */
class ChatSourcesAndHistoryTest {

    private static VectorStorePort vectors(VectorStorePort.RetrievedDocument... docs) {
        VectorStorePort port = mock(VectorStorePort.class);
        lenient().when(port.findRelevantDocuments(anyString(), anyInt()))
                .thenReturn(List.of(docs));
        return port;
    }

    private static LlmPort llmAnswering(String answer,
                                       AtomicReference<String> promptSeen) {
        LlmPort llm = mock(LlmPort.class);
        when(llm.complete(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    if (promptSeen != null) promptSeen.set(invocation.getArgument(0));
                    return answer;
                });
        return llm;
    }

    @Test
    @DisplayName("answer carries retrieved sources, best first, without duplicates")
    void answer_sourcesAttachedInOrder() {
        ApiScopeChatService service = service(
                vectors(document("GET", "/api/users", RELEVANT_SCORE),
                        document("GET", "/api/users", RELEVANT_SCORE),
                        document("POST", "/api/users", RELEVANT_SCORE)),
                llmAnswering("Use [GET] /api/users.", null));

        ChatResponse response = service.answer(new ChatRequest("list users", List.of()));

        assertThat(response.answer()).contains("[GET] /api/users");
        var sourceKeys = response.sources().stream()
                .map(s -> s.method() + " " + s.path()).toList();
        assertThat(sourceKeys.get(0)).isEqualTo("GET /api/users");
        assertThat(sourceKeys).contains("POST /api/users");
        assertThat(sourceKeys).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("follow-up question retrieves via history citations")
    void followUp_usesHistoryForRetrieval() {
        ApiScopeChatService service = service(
                vectors(document("DELETE", "/api/users/{id}", RELEVANT_SCORE)),
                llmAnswering("Use [DELETE] /api/users/{id}.", null));

        ChatResponse response = service.answer(new ChatRequest(
                "what about deleting it?",
                List.of(new ChatRequest.HistoryMessage("assistant",
                        "Use [GET] /api/users to list users."))));

        assertThat(response.sources()).extracting(s -> s.method() + " " + s.path())
                .contains("DELETE /api/users/{id}");
    }

    @Test
    @DisplayName("no LLM configured: plain message, empty sources, retrieval not needed")
    void noLlm_plainMessageEmptySources() {
        ApiScopeChatService service = service(
                vectors(document("GET", "/api/users", RELEVANT_SCORE)), null);

        ChatResponse response = service.answer(new ChatRequest("list users", List.of()));

        assertThat(response.answer()).contains("AI chat is not configured");
        assertThat(response.sources()).isEmpty();
    }

    @Test
    @DisplayName("streaming with no LLM emits empty sources then the not-configured token")
    void streamNoLlm_sourcesThenToken() {
        ApiScopeChatService service = service(vectors(), null);

        StepVerifier.create(service.streamEvents(new ChatRequest("hi", List.of())))
                .expectNextMatches(event -> "sources".equals(event.type())
                        && "[]".equals(event.data()))
                .expectNextMatches(event -> "token".equals(event.type())
                        && event.data().contains("not configured"))
                .verifyComplete();
    }

    @Test
    @DisplayName("streaming LLM failure surfaces after the sources event, not instead of it")
    void streamError_afterSources() {
        LlmPort llm = mock(LlmPort.class);
        when(llm.stream(anyString(), anyString(), anyString()))
                .thenReturn(Flux.error(new IllegalStateException("provider down")));
        ApiScopeChatService service = service(
                vectors(document("GET", "/api/users", RELEVANT_SCORE)), llm);

        StepVerifier.create(service.streamEvents(
                        new ChatRequest("list users", List.of())))
                .expectNextMatches(event -> "sources".equals(event.type())
                        && event.data().contains("/api/users"))
                .expectNextMatches(event -> "error".equals(event.type())
                        && event.data().contains("\"kind\":\"llm-error\""))
                .verifyComplete();
    }

    @Test
    @DisplayName("custom system prompt is used; blank custom prompt falls back to default")
    void systemPrompt_selection() {
        AtomicReference<String> promptSeen = new AtomicReference<>();
        ApiScopeChatService custom = serviceWithPrompt("CUSTOM {context}",
                llmAnswering("ok", promptSeen));
        custom.answer(new ChatRequest("list users", List.of()));
        assertThat(promptSeen.get()).isEqualTo("CUSTOM {context}");

        ApiScopeChatService blank = serviceWithPrompt("   ",
                llmAnswering("ok", promptSeen));
        blank.answer(new ChatRequest("list users", List.of()));
        assertThat(promptSeen.get()).contains("Assumption:");

        // A custom prompt without {context} would silently drop the
        // retrieved documentation: fall back to the default prompt.
        ApiScopeChatService noContext = serviceWithPrompt(
                "Answer tersely.", llmAnswering("ok", promptSeen));
        noContext.answer(new ChatRequest("list users", List.of()));
        assertThat(promptSeen.get()).contains("Assumption:")
                .contains("{context}");
    }

    @SuppressWarnings("unchecked")
    private static ApiScopeChatService serviceWithPrompt(String systemPrompt, LlmPort llm) {
        ApiScopeProperties properties = new ApiScopeProperties(
                true, 5, systemPrompt, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
        VectorStorePort vectorStore =
                vectors(document("GET", "/api/users", RELEVANT_SCORE));
        ObjectProvider<VectorStorePort> vectorProvider = mock(ObjectProvider.class);
        lenient().when(vectorProvider.getIfAvailable()).thenReturn(vectorStore);
        ObjectProvider<LlmPort> llmProvider = mock(ObjectProvider.class);
        lenient().when(llmProvider.getIfAvailable()).thenReturn(llm);
        RetrievalService retrieval = new RetrievalService(
                ChatServiceTestSupport::endpoints, vectorProvider, properties);
        return new ApiScopeChatService(llmProvider, properties, retrieval,
                new QueryExpander());
    }

    @Test
    @DisplayName("sources JSON escapes quotes and backslashes in paths")
    void sourcesJson_escapes() {
        String json = ApiScopeChatService.sourcesJson(List.of(
                new com.apiscope.core.retrieval.RetrievedEndpoint(
                        "GET", "/api/\"odd\"\\path", "text", 0.9)));

        assertThat(json).isEqualTo(
                "[{\"method\":\"GET\",\"path\":\"/api/\\\"odd\\\"\\\\path\""
                        + ",\"serviceName\":\"local\"}]");
        assertThat(ChatStreamEvent.sources(json).type()).isEqualTo("sources");
    }

    @Test
    @DisplayName("sources JSON carries the owning service name")
    void sourcesJson_includesServiceName() {
        String json = ApiScopeChatService.sourcesJson(List.of(
                new com.apiscope.core.retrieval.RetrievedEndpoint(
                        "GET", "/api/users", "text", 0.9, "billing")));

        assertThat(json).isEqualTo(
                "[{\"method\":\"GET\",\"path\":\"/api/users\""
                        + ",\"serviceName\":\"billing\"}]");
    }
}
