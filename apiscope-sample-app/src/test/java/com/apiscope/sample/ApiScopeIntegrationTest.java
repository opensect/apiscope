package com.apiscope.sample;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration test that starts a full Spring Boot application context and verifies
 * that the APIScope starter wires up correctly end-to-end.
 *
 * <h2>Why this test matters</h2>
 * <p>Unit tests (with Mockito) check individual classes in isolation. This integration
 * test checks that all the pieces connect correctly — auto-configuration, component
 * scanning, MVC routing, CORS configuration, and Bean Validation all fire in the right
 * order when a real Spring context starts.</p>
 *
 * <h2>How AI dependencies are handled</h2>
 * <p>There are none in Java: AI lives in the separate Python AI service,
 * disabled here via {@code apiscope.ai-service.enabled=false}. The app
 * must still boot and serve every non-AI endpoint, and AI endpoints must
 * answer 503 {@code ai-service-unavailable} — that degradation contract
 * is asserted below. Tests run in CI with zero external dependencies.</p>
 *
 * <h2>Key scenarios tested</h2>
 * <ul>
 *   <li>The auto-configuration registers the endpoints controller correctly.</li>
 *   <li>The endpoints listing API returns HTTP 200 with a JSON array.</li>
 *   <li>Bean Validation rejects blank questions with HTTP 400.</li>
 *   <li>GET on the chat endpoint returns HTTP 405 (POST-only).</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        // AI service disabled: no external process needed in CI, and the
        // graceful-degradation contract is exercised end to end.
        "apiscope.ai-service.enabled=false",
})
class ApiScopeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    // ── Tests ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("GET /apiscope/api/endpoints — returns HTTP 200 with JSON array")
    void endpoints_returnsOkWithJsonArray() throws Exception {
        mockMvc.perform(get("/apiscope/api/endpoints")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    @DisplayName("GET /apiscope/api/chat — returns HTTP 405 (endpoint is POST-only)")
    void chatGet_returns405_methodNotAllowed() throws Exception {
        mockMvc.perform(get("/apiscope/api/chat")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("POST /apiscope/api/chat with blank question — returns HTTP 400 (Bean Validation)")
    void chatPost_withBlankQuestion_returns400() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /apiscope/api/chat with missing question field — returns HTTP 400")
    void chatPost_withMissingQuestion_returns400() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /apiscope/api/chat with whitespace-only question — returns HTTP 400")
    void chatPost_withWhitespaceOnlyQuestion_returns400() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"   \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET /apiscope/api/status — backend ok, AI unavailable when disabled")
    void status_aiDisabled_backendOk() throws Exception {
        mockMvc.perform(get("/apiscope/api/status")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backend").value("ok"))
                .andExpect(jsonPath("$.index.state").value("unavailable"))
                .andExpect(jsonPath("$.aiService.enabled").value(false))
                .andExpect(jsonPath("$.aiService.reachable").value(false))
                .andExpect(jsonPath("$.llm.configured").value(false));
    }

    @Test
    @DisplayName("POST /apiscope/api/chat — 503 ai-service-unavailable when disabled")
    void chat_aiDisabled_returns503() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"How do I create a user?\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.kind").value("ai-service-unavailable"));
    }
}
