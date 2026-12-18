package com.apiscope.core.chat;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.aiservice.AiServiceException;
import com.apiscope.core.aiservice.DocumentSyncService;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.ratelimit.RateLimiterService;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP-layer tests for ApiScopeChatController: chat/reindex proxy to
 * the AI service client; rate limiting lives in the interceptor.
 */
@WebMvcTest(ApiScopeChatController.class)
@Import(ApiScopeChatControllerTest.TestConfig.class)
class ApiScopeChatControllerTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        ApiScopeProperties apiScopeProperties() {
            return new ApiScopeProperties(
                    true,
                    new ApiScopeProperties.RateLimit(true, 20, List.of()),
                    new ApiScopeProperties.Cors(List.of("http://localhost:5173")),
                    null
            );
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AiServiceClient aiService;

    @MockitoBean
    private EndpointRepository endpointRepository;

    @MockitoBean
    private DocumentSyncService documentSync;

    /**
     * RateLimiterService is mocked because the interceptor (registered
     * by ApiScopeMvcConfigurer) depends on it.
     */
    @MockitoBean
    private RateLimiterService rateLimiterService;

    @BeforeEach
    void allowRateLimitByDefault() {
        when(rateLimiterService.tryConsume(anyString())).thenReturn(true);
    }

    @Test
    @DisplayName("POST /chat with valid question returns 200 and the AI answer")
    void postChat_withValidQuestion_returns200() throws Exception {
        when(aiService.chat(any())).thenReturn(new ChatResponse("Use POST /api/users"));

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatRequest("How do I create a user?"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Use POST /api/users"));
    }

    @Test
    @DisplayName("POST /chat with blank question returns 400 Bad Request")
    void postChat_withBlankQuestion_returns400() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /chat with null question returns 400 Bad Request")
    void postChat_withNullQuestion_returns400() throws Exception {
        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": null}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /chat returns 429 when rate limit exceeded (interceptor-level)")
    void postChat_returns429_whenRateLimitExceeded() throws Exception {
        when(rateLimiterService.tryConsume(anyString())).thenReturn(false);

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatRequest("How do I create a user?"))))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("GET /chat returns 405 Method Not Allowed")
    void getChat_returns405() throws Exception {
        mockMvc.perform(get("/apiscope/api/chat"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("GET /endpoints returns 200 with the list of scanned endpoints")
    void getEndpoints_returns200WithEndpointList() throws Exception {
        ApiEndpointMetadata fakeEndpoint =
                new ApiEndpointMetadata("/api/users", "GET", "UserController", "getAllUsers",
                        "List all users", List.of(), List.of(), List.of(), null, null);
        when(endpointRepository.getScannedEndpoints()).thenReturn(List.of(fakeEndpoint));

        mockMvc.perform(get("/apiscope/api/endpoints"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].path").value("/api/users"))
                .andExpect(jsonPath("$[0].httpMethod").value("GET"))
                .andExpect(jsonPath("$[0].controllerName").value("UserController"));
    }

    @Test
    @DisplayName("GET /endpoints returns 200 with empty list when none scanned")
    void getEndpoints_returnsEmptyList_whenNoneScanned() throws Exception {
        when(endpointRepository.getScannedEndpoints()).thenReturn(List.of());

        mockMvc.perform(get("/apiscope/api/endpoints"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @DisplayName("POST /admin/reindex returns 200 when the AI service accepts")
    void postReindex_returns200_whenReindexSucceeds() throws Exception {
        when(endpointRepository.getScannedEndpoints()).thenReturn(List.of());

        mockMvc.perform(post("/apiscope/api/admin/reindex"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("POST /admin/reindex returns 409 when no endpoints were scanned")
    void postReindex_returns409_whenNoEndpoints() throws Exception {
        when(endpointRepository.getScannedEndpoints()).thenReturn(List.of());
        doThrow(new AiServiceException(409, "no-endpoints", "nothing scanned"))
                .when(documentSync).reindex(any());

        mockMvc.perform(post("/apiscope/api/admin/reindex"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.kind").value("no-endpoints"));
    }

    @Test
    @DisplayName("POST /admin/reindex returns 503 when the AI service is down")
    void postReindex_returns503_whenAiServiceDown() throws Exception {
        when(endpointRepository.getScannedEndpoints()).thenReturn(List.of());
        doThrow(AiServiceException.unavailable(null))
                .when(documentSync).reindex(any());

        mockMvc.perform(post("/apiscope/api/admin/reindex"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.kind").value("ai-service-unavailable"));
    }

    @Test
    @DisplayName("POST /chat AI-service failure is proxied with its kind")
    void postChat_aiFailure_proxiedWithKind() throws Exception {
        when(aiService.chat(any())).thenThrow(new AiServiceException(
                502, "llm-error", "The AI model could not answer right now."));

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ChatRequest("How do I create a user?"))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.kind").value("llm-error"))
                .andExpect(jsonPath("$.error")
                        .value(org.hamcrest.Matchers.containsString(
                                "AI model could not answer")));
    }

    @Test
    @DisplayName("POST /chat with the AI service down returns 503 ai-service-unavailable")
    void postChat_aiServiceDown_returns503() throws Exception {
        when(aiService.chat(any()))
                .thenThrow(AiServiceException.unavailable(null));

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ChatRequest("How do I create a user?"))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.kind").value("ai-service-unavailable"));
    }

    @Test
    @DisplayName("POST /chat with null history role returns 400, null turn tolerated")
    void postChat_historyValidation() throws Exception {
        when(aiService.chat(any())).thenReturn(new ChatResponse("ok"));

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"hi\",\"history\":"
                                + "[{\"role\":null,\"content\":\"x\"}]}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/apiscope/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"hi\",\"history\":[null]}"))
                .andExpect(status().isOk());
    }

}
