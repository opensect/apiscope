package com.apiscope.sample.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The {@code security-demo} profile: billing endpoints require HTTP Basic
 * auth, refunds require ADMIN ({@code @PreAuthorize}), liveness stays
 * public. The companion guarantee — default boot completely open — is
 * covered by {@code BillingApiIntegrationTest} (no credentials there).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(SecurityDemoIntegrationTest.TestBeans.class)
@TestPropertySource(properties = {
        "spring.profiles.active=ollama,security-demo",
        "spring.ai.ollama.chat.enabled=false",
        "spring.ai.ollama.embedding.enabled=false",
        "apiscope.vector-store-path=/tmp/apiscope-security-test-vector.json",
        "sample.downstream.base-url=http://[::1]:1",
        "sample.downstream.connect-timeout=500ms",
        "sample.downstream.read-timeout=1s"
})
class SecurityDemoIntegrationTest {

    @TestConfiguration
    static class TestBeans {
        @Bean
        public ChatClient.Builder chatClientBuilder() {
            ChatClient.Builder builder = mock(ChatClient.Builder.class);
            ChatClient client = mock(ChatClient.class);
            org.mockito.Mockito.when(builder.build()).thenReturn(client);
            return builder;
        }
    }

    @MockitoBean
    private VectorStore vectorStore;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void billingRequiresAuthAndRefundsRequireAdmin() throws Exception {
        mockMvc.perform(get("/api/v1/billing/invoices"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/billing/invoices")
                        .header(HttpHeaders.AUTHORIZATION, basic("user", "user123")))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/billing/invoices")
                        .header(HttpHeaders.AUTHORIZATION, basic("user", "wrong")))
                .andExpect(status().isUnauthorized());

        // Liveness stays public.
        mockMvc.perform(get("/api/v1/billing/ping"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/health"))
                .andExpect(jsonPath("$.status").exists());

        String body = """
                {"customerName":"Secure Customer","customerEmail":"secure@example.com",
                 "amount":200.00,"currency":"INR","dueDate":"%s"}"""
                .formatted(LocalDate.now().plusDays(30));
        String created = mockMvc.perform(post("/api/v1/billing/invoices")
                        .header(HttpHeaders.AUTHORIZATION, basic("admin", "admin123"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long invoiceId = objectMapper.readTree(created).get("id").asLong();

        String refund = "{\"amount\":50.00,\"reason\":\"security demo\"}";
        mockMvc.perform(post("/api/v1/billing/invoices/" + invoiceId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, basic("user", "user123"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refund))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/billing/invoices/" + invoiceId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, basic("admin", "admin123"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refund))
                .andExpect(status().isCreated());
    }
}
