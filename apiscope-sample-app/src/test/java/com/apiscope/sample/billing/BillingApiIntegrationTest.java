package com.apiscope.sample.billing;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-context tests for the billing downstream area and the demo
 * endpoints' graceful failure. The downstream base URL points at a dead
 * port, so every demo technique must answer a clean 502 while the app
 * itself (billing CRUD, actuator) stays fully up. Default boot is open:
 * no credentials anywhere in this class.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(BillingApiIntegrationTest.TestBeans.class)
@TestPropertySource(properties = {
        "spring.profiles.active=ollama",
        "spring.ai.ollama.chat.enabled=false",
        "spring.ai.ollama.embedding.enabled=false",
        "apiscope.vector-store-path=/tmp/apiscope-billing-test-vector.json",
        // Dead downstream: connection refused immediately.
        "sample.downstream.base-url=http://[::1]:1",
        "sample.downstream.connect-timeout=500ms",
        "sample.downstream.read-timeout=1s",
        "management.endpoint.health.show-details=always"
})
class BillingApiIntegrationTest {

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

    private String createInvoiceBody(String email) {
        return """
                {"customerName":"Test Customer","customerEmail":"%s",
                 "amount":499.00,"currency":"INR","description":"integration test",
                 "dueDate":"%s"}""".formatted(email, LocalDate.now().plusDays(30));
    }

    private long createInvoice(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createInvoiceBody(email)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("invoiceNumber").asText()).startsWith("INV-");
        assertThat(body.get("status").asText()).isEqualTo("ISSUED");
        return body.get("id").asLong();
    }

    @Test
    void createGetAndIdempotentReplay() throws Exception {
        long id = createInvoice("replay@example.com");

        mockMvc.perform(get("/api/v1/billing/invoices/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerEmail").value("replay@example.com"));

        // Same Idempotency-Key twice: first 201, replay 200 with same id.
        MvcResult first = mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "test-key-1")
                        .content(createInvoiceBody("idem@example.com")))
                .andExpect(status().isCreated())
                .andReturn();
        long firstId = objectMapper.readTree(
                first.getResponse().getContentAsString()).get("id").asLong();
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "test-key-1")
                        .content(createInvoiceBody("idem@example.com")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(firstId));
    }

    @Test
    void validationFailureReturnsFieldErrors() throws Exception {
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"customerName":"","customerEmail":"not-an-email",
                                 "amount":-5,"currency":"rupees"}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.fieldErrors.customerEmail").exists())
                .andExpect(jsonPath("$.fieldErrors.amount").exists())
                .andExpect(jsonPath("$.fieldErrors.currency").exists());
    }

    @Test
    void unknownInvoiceReturns404ErrorBody() throws Exception {
        mockMvc.perform(get("/api/v1/billing/invoices/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("999999")));
    }

    @Test
    void listInvoicesPaginatesSortsAndFilters() throws Exception {
        mockMvc.perform(get("/api/v1/billing/invoices")
                        .param("page", "0").param("size", "2")
                        .param("sort", "issuedAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.page.totalElements").value(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(3)))
                .andExpect(jsonPath("$.page.totalPages").value(
                        org.hamcrest.Matchers.greaterThanOrEqualTo(2)));

        mockMvc.perform(get("/api/v1/billing/invoices")
                        .param("status", "PAID")
                        .param("customerEmail", "alice@example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].invoiceNumber").value("INV-000001"));
    }

    @Test
    void refundFlowUpdatesStatusAndRejectsOverRefund() throws Exception {
        long id = createInvoice("refund@example.com");
        // Prime the cache, then refund: the next read must not be stale.
        mockMvc.perform(get("/api/v1/billing/invoices/" + id))
                .andExpect(jsonPath("$.status").value("ISSUED"));

        mockMvc.perform(post("/api/v1/billing/invoices/" + id + "/refunds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.00,\"reason\":\"partial\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        mockMvc.perform(get("/api/v1/billing/invoices/" + id))
                .andExpect(jsonPath("$.status").value("PARTIALLY_REFUNDED"))
                .andExpect(jsonPath("$.refundedAmount").value(100.00));

        mockMvc.perform(post("/api/v1/billing/invoices/" + id + "/refunds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000.00,\"reason\":\"too much\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(get("/api/v1/billing/invoices/" + id + "/refunds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void multipartAttachmentUpload() throws Exception {
        long id = createInvoice("attach@example.com");
        MockMultipartFile file = new MockMultipartFile(
                "file", "receipt.pdf", MediaType.APPLICATION_PDF_VALUE,
                "%PDF-1.4 demo".getBytes());

        mockMvc.perform(multipart("/api/v1/billing/invoices/" + id + "/attachment")
                        .file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("receipt.pdf"))
                .andExpect(jsonPath("$.invoiceId").value(id));

        MockMultipartFile bad = new MockMultipartFile(
                "file", "evil.exe", MediaType.APPLICATION_OCTET_STREAM_VALUE,
                "MZ".getBytes());
        mockMvc.perform(multipart("/api/v1/billing/invoices/" + id + "/attachment")
                        .file(bad))
                .andExpect(status().isBadRequest());
    }

    @Test
    void asyncNotificationIsRecordedAfterCreate() throws Exception {
        long id = createInvoice("notify@example.com");
        String invoiceNumber = objectMapper.readTree(mockMvc.perform(
                        get("/api/v1/billing/invoices/" + id))
                .andReturn().getResponse().getContentAsString())
                .get("invoiceNumber").asText();

        boolean found = false;
        for (int attempt = 0; attempt < 30 && !found; attempt++) {
            String body = mockMvc.perform(get("/api/v1/billing/notifications/recent"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            found = body.contains(invoiceNumber) && body.contains("sample-async-");
            if (!found) {
                Thread.sleep(100);
            }
        }
        assertThat(found).as("async notification for %s", invoiceNumber).isTrue();
    }

    @Test
    void everyDemoTechniqueFailsGracefullyWhenDownstreamDown() throws Exception {
        for (String technique : new String[]{
                "rest-template", "rest-client", "web-client", "feign"}) {
            mockMvc.perform(post("/api/v1/demo/clients/" + technique + "/invoices")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(createInvoiceBody("down@example.com")))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.status").value(502))
                    .andExpect(jsonPath("$.message").value(
                            org.hamcrest.Matchers.containsString("unavailable")));
            mockMvc.perform(get("/api/v1/demo/clients/" + technique + "/invoices/1"))
                    .andExpect(status().isBadGateway());
        }
        // The app itself is still up and serving.
        mockMvc.perform(get("/api/v1/billing/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void actuatorHealthInfoAndMetricsExposed() throws Exception {
        // Downstream is dead in this context, so overall health is DOWN
        // (503) with the downstream component saying why — honest health.
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.components.downstream.status").value("DOWN"))
                .andExpect(jsonPath("$.components.db.status").value("UP"));
        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app.name").exists());
        mockMvc.perform(get("/actuator/metrics"))
                .andExpect(status().isOk());
    }
}
