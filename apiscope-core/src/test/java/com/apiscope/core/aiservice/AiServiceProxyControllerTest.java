package com.apiscope.core.aiservice;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Frontend {@code /apiscope/api/llm/*} paths proxied to the AI service
 * with shapes unchanged; keys forwarded in bodies, never echoed.
 */
class AiServiceProxyControllerTest {

    private StubAiService stub;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        stub = new StubAiService();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new AiServiceProxyController(stub.client())).build();
    }

    @AfterEach
    void tearDown() {
        stub.close();
    }

    @Test
    @DisplayName("GET models/config/usage proxy through with shapes unchanged")
    void getEndpointsProxy() throws Exception {
        stub.handler = request -> switch (request.path()) {
            case "/internal/v1/models?provider=gemini" ->
                    StubAiService.Response.json(200, """
                            {"provider":"gemini","configuredChatModel":"m1",
                             "configuredEmbeddingModel":null,"models":[]}""");
            case "/internal/v1/config" ->
                    StubAiService.Response.json(200, """
                            {"runtimeConfigEnabled":true,
                             "chat":{"provider":"groq","model":"llama",
                                     "apiKeyRequired":true,
                                     "apiKeyConfigured":true,
                                     "configured":true,"source":"runtime",
                                     "problem":null},
                             "embedding":{"provider":"ollama","model":"nomic",
                                          "apiKeyRequired":false,
                                          "apiKeyConfigured":false,
                                          "configured":true,
                                          "source":"environment",
                                          "problem":null},
                             "providers":[]}""");
            default -> StubAiService.Response.json(200,
                    "{\"since\":\"2026-12-18T00:00:00Z\",\"entries\":[]}");
        };

        mockMvc.perform(get("/apiscope/api/llm/models")
                        .param("provider", "gemini"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("gemini"))
                .andExpect(jsonPath("$.configuredChatModel").value("m1"));
        mockMvc.perform(get("/apiscope/api/llm/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chat.provider").value("groq"))
                .andExpect(jsonPath("$.embedding.provider").value("ollama"));
        mockMvc.perform(get("/apiscope/api/llm/usage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries").isArray());
    }

    @Test
    @DisplayName("POST models/config forward the entered key; response never echoes it")
    void postEndpointsForwardKey() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200,
                "{\"side\":{\"provider\":\"groq\"},\"message\":\"ok\"}");

        mockMvc.perform(post("/apiscope/api/llm/models")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"groq\","
                                + "\"apiKey\":\"entered-secret-key\"}"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        org.hamcrest.Matchers.not(
                                org.hamcrest.Matchers.containsString(
                                        "entered-secret-key"))));
        mockMvc.perform(post("/apiscope/api/llm/config/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"groq\",\"model\":\"llama\","
                                + "\"apiKey\":\"entered-secret-key\"}"))
                .andExpect(status().isOk());

        assertThat(stub.requests).hasSize(2);
        assertThat(stub.requests.get(0).body())
                .contains("entered-secret-key");
        assertThat(stub.requests.get(1).path())
                .isEqualTo("/internal/v1/config/chat");
        assertThat(stub.requests.get(1).body())
                .contains("entered-secret-key");
    }

    @Test
    @DisplayName("embedding apply/clear does not duplicate the AI service reindex")
    void embeddingChangeNoDuplicateReindex() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200, "{}");

        mockMvc.perform(post("/apiscope/api/llm/config/embedding")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"ollama\","
                                + "\"model\":\"nomic-embed-text\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/apiscope/api/llm/config/embedding/clear"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/apiscope/api/llm/usage/reset"))
                .andExpect(status().isOk());

        // The AI service reindexes itself on embedding apply/clear
        // (reindexTriggered in its answer); Java must not ask again.
        Thread.sleep(300);
        assertThat(stub.requestsTo("/index/reindex")).isEmpty();
        assertThat(stub.requestsTo("/usage/reset")).hasSize(1);
    }

    @Test
    @DisplayName("AI service error is proxied; down service answers 503")
    void errorMapping() throws Exception {
        stub.handler = request -> StubAiService.Response.json(502,
                "{\"error\":\"key rejected\",\"kind\":\"llm-key-rejected\"}");
        mockMvc.perform(get("/apiscope/api/llm/models"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.kind").value("llm-key-rejected"))
                .andExpect(jsonPath("$.error").value("key rejected"));

        var downMvc = MockMvcBuilders.standaloneSetup(
                new AiServiceProxyController(stub.client(stub.properties(false, null)))).build();
        downMvc.perform(get("/apiscope/api/llm/config"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.kind")
                        .value("ai-service-unavailable"));
    }

    @Test
    @DisplayName("oversized provider/key are rejected before any proxy call")
    void validation() throws Exception {
        mockMvc.perform(get("/apiscope/api/llm/models")
                        .param("provider", "x".repeat(51)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/apiscope/api/llm/models")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"groq\",\"apiKey\":\""
                                + "k".repeat(4097) + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(stub.requests).isEmpty();
    }
}
