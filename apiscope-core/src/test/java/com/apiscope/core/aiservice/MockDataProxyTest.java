package com.apiscope.core.aiservice;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.testing.MockDataController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /apiscope/api/testing/mock-data}: endpoint metadata is
 * resolved Java-side and forwarded to the AI service; unknown endpoints
 * stay 404 and a down service answers 503 — never invented values.
 */
class MockDataProxyTest {

    private StubAiService stub;
    private MockMvc mockMvc;

    private static ApiEndpointMetadata endpoint(String service) {
        return new ApiEndpointMetadata("/api/users/{id}", "GET",
                "UserController", "com.example", "getUser", "Get a user",
                List.of("id"), List.of(), List.of(), null, List.of(),
                "UserResponse", false, false, service,
                List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @BeforeEach
    void setUp() throws Exception {
        stub = new StubAiService();
        var endpoints = List.of(endpoint("payments"), endpoint("billing"));
        mockMvc = MockMvcBuilders.standaloneSetup(new MockDataController(
                () -> endpoints, stub.client())).build();
    }

    @AfterEach
    void tearDown() {
        stub.close();
    }

    @Test
    @DisplayName("known endpoint: metadata forwarded, values returned")
    void knownEndpoint() throws Exception {
        stub.handler = request -> StubAiService.Response.json(200, """
                {"source":"llm","provider":"ollama","message":"Generated",
                 "values":{"pathParams":{"id":"7"},"queryParams":{},
                           "headers":{},"body":null}}""");

        mockMvc.perform(post("/apiscope/api/testing/mock-data")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMethod\":\"GET\","
                                + "\"path\":\"/api/users/{id}\","
                                + "\"serviceName\":\"billing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("llm"))
                .andExpect(jsonPath("$.values.pathParams.id").value("7"));

        assertThat(stub.requests).hasSize(1);
        assertThat(stub.requests.get(0).path())
                .isEqualTo("/internal/v1/mock-data");
        // The billing endpoint was resolved, not the local payments one.
        assertThat(stub.requests.get(0).body()).contains("\"billing\"");
    }

    @Test
    @DisplayName("unknown endpoint stays 404 and never calls the AI service")
    void unknownEndpoint() throws Exception {
        mockMvc.perform(post("/apiscope/api/testing/mock-data")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMethod\":\"DELETE\","
                                + "\"path\":\"/api/nope\"}"))
                .andExpect(status().isNotFound());
        assertThat(stub.requests).isEmpty();
    }

    @Test
    @DisplayName("AI service down answers 503 ai-service-unavailable")
    void serviceDown() throws Exception {
        var downMvc = MockMvcBuilders.standaloneSetup(new MockDataController(
                () -> List.of(endpoint("payments")),
                stub.client(stub.properties(false, null)))).build();

        downMvc.perform(post("/apiscope/api/testing/mock-data")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"httpMethod\":\"GET\","
                                + "\"path\":\"/api/users/{id}\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.kind")
                        .value("ai-service-unavailable"));
    }

    @Test
    @DisplayName("missing method/path is a 400 before any lookup")
    void validation() throws Exception {
        mockMvc.perform(post("/apiscope/api/testing/mock-data")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        assertThat(stub.requests).isEmpty();
    }
}
