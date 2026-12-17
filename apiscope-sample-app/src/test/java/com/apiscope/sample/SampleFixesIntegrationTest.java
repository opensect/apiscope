package com.apiscope.sample;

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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression tests for the sample-app hardening pass: idempotency payload
 * conflicts, consistent ApiError shapes, product validation, null JSON
 * bodies, cancel restock/refund, inventory/analytics honesty, attachment
 * sanitising, H2 console off by default, and health groups.
 * Same context configuration as BillingApiIntegrationTest so the Spring
 * context (and its database) is shared; tests use unique SKUs/keys.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Import(SampleFixesIntegrationTest.TestBeans.class)
@TestPropertySource(properties = {
        "spring.profiles.active=ollama",
        "spring.ai.ollama.chat.enabled=false",
        "spring.ai.ollama.embedding.enabled=false",
        "apiscope.vector-store-path=/tmp/apiscope-billing-test-vector.json",
        "sample.downstream.base-url=http://[::1]:1",
        "sample.downstream.connect-timeout=500ms",
        "sample.downstream.read-timeout=1s",
        "management.endpoint.health.show-details=always"
})
class SampleFixesIntegrationTest {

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

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String invoiceBody(String email, String amount, String currency) {
        return """
                {"customerName":"Fix Customer","customerEmail":"%s",
                 "amount":%s,"currency":"%s","dueDate":"%s"}"""
                .formatted(email, amount, currency, LocalDate.now().plusDays(30));
    }

    private long createInvoice(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invoiceBody(email, "499.00", "INR")))
                .andExpect(status().isCreated())
                .andReturn();
        return json(result).get("id").asLong();
    }

    @Test
    void idempotencyKeyWithDifferentPayloadConflicts() throws Exception {
        String key = "fix-key-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", key)
                        .content(invoiceBody("idem-fix@example.com", "100.00", "INR")))
                .andExpect(status().isCreated());
        // Same key, different amount: 409, not the original invoice.
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", key)
                        .content(invoiceBody("idem-fix@example.com", "200.00", "INR")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
        // Overlong key: 400 instead of a database truncation 500.
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "k".repeat(300))
                        .content(invoiceBody("idem-fix@example.com", "100.00", "INR")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidCurrencyCodeRejected() throws Exception {
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invoiceBody("cur@example.com", "10.00", "ZZZ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("ISO 4217")));
    }

    @Test
    void badSortTypeMismatchAndMalformedJsonAreApiErrors() throws Exception {
        mockMvc.perform(get("/api/v1/billing/invoices")
                        .param("sort", "idempotencyKey,asc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        mockMvc.perform(get("/api/v1/billing/invoices")
                        .param("sort", "noSuchField,asc"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/billing/invoices/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.fieldErrors").exists());
    }

    @Test
    void refundLocationResolvesAndAttachmentIsSanitised() throws Exception {
        long id = createInvoice("attach-fix@example.com");
        MvcResult refund = mockMvc.perform(post("/api/v1/billing/invoices/" + id + "/refunds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10.00,\"reason\":\"fix\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String location = refund.getResponse().getHeader("Location");
        assertThat(location).isNotNull();
        String path = location.substring(location.indexOf("/api/"));
        mockMvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(10.00));

        MockMultipartFile traversal = new MockMultipartFile(
                "file", "../../evil.pdf", MediaType.APPLICATION_PDF_VALUE,
                "%PDF-1.4".getBytes());
        mockMvc.perform(multipart("/api/v1/billing/invoices/" + id + "/attachment")
                        .file(traversal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("evil.pdf"));

        MockMultipartFile mismatched = new MockMultipartFile(
                "file", "receipt.pdf", MediaType.TEXT_HTML_VALUE,
                "<html></html>".getBytes());
        mockMvc.perform(multipart("/api/v1/billing/invoices/" + id + "/attachment")
                        .file(mismatched))
                .andExpect(status().isBadRequest());

        mockMvc.perform(multipart("/api/v1/billing/invoices/" + id + "/attachment"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void productValidationDuplicateSalePriceAndSearch() throws Exception {
        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        String sku = "FIX-" + UUID.randomUUID().toString().substring(0, 8);
        String name = "FixWidget" + sku;
        MvcResult created = mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sku":"%s","name":"%s","price":100.00,
                                 "salePrice":150.00,"stockQuantity":0}"""
                                .formatted(sku, name)))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertThat(json(created).get("error").asText()).contains("salePrice");

        created = mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sku":"%s","name":"%s","price":100.00,
                                 "salePrice":80.00,"stockQuantity":0}"""
                                .formatted(sku, name)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.salePrice").value(80.00))
                .andReturn();
        long productId = json(created).get("productId").asLong();

        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"%s\",\"name\":\"dup\"}".formatted(sku)))
                .andExpect(status().isConflict());

        // salePrice persisted and readable; pricing update persists too.
        mockMvc.perform(get("/api/v1/products/" + productId))
                .andExpect(jsonPath("$.salePrice").value(80.00));
        mockMvc.perform(put("/api/v1/products/" + productId + "/pricing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"price\":120.00,\"salePrice\":90.00}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/products/" + productId))
                .andExpect(jsonPath("$.price").value(120.00))
                .andExpect(jsonPath("$.salePrice").value(90.00));

        // inStock filters only when provided (this product has 0 stock).
        mockMvc.perform(get("/api/v1/products/search").param("q", name))
                .andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(get("/api/v1/products/search")
                        .param("q", name).param("inStock", "true"))
                .andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(get("/api/v1/products/search")
                        .param("q", name).param("inStock", "false"))
                .andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(get("/api/v1/products/search")
                        .param("sortBy", "bogus"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void explicitNullJsonBodiesDoNot500() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content("null"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":null}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/checkout")
                        .contentType(MediaType.APPLICATION_JSON).content("null"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancelRestocksAndRefundsPayment() throws Exception {
        int stockBefore = stockOf("P002");
        MvcResult checkout = mockMvc.perform(post("/api/v1/checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"productId":"P002","quantity":2,
                                 "paymentMethodId":"pm_fix_test"}"""))
                .andExpect(status().isCreated())
                .andReturn();
        String orderId = json(checkout).get("orderId").asText();
        assertThat(stockOf("P002")).isEqualTo(stockBefore - 2);

        mockMvc.perform(post("/api/v1/orders/" + orderId + "/cancel")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundInitiated").value(true))
                .andExpect(jsonPath("$.restockedQuantity").value(2));
        assertThat(stockOf("P002")).isEqualTo(stockBefore);

        // Repeat cancel stays idempotent and does not restock twice.
        mockMvc.perform(post("/api/v1/orders/" + orderId + "/cancel")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundInitiated").value(false));
        assertThat(stockOf("P002")).isEqualTo(stockBefore);
    }

    private int stockOf(String sku) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/inventory/stock")
                        .param("sku", sku))
                .andExpect(status().isOk()).andReturn();
        return json(result).get("items").get(0).get("stockQuantity").asInt();
    }

    @Test
    void checkoutRejectsMalformedPaymentMethodId() throws Exception {
        mockMvc.perform(post("/api/v1/checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"productId":"P001","quantity":1,
                                 "paymentMethodId":"bad id with spaces"}"""))
                .andExpect(status().isBadRequest());
    }

    @Test
    void inventoryAdjustClampLowStockValuationAndWarehouseFilter() throws Exception {
        String sku = "ADJ-" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/v1/products")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sku":"%s","name":"Adjustable","price":10.00,
                                 "stockQuantity":5,"warehouseId":"WH-FIX"}"""
                                .formatted(sku)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"%s\",\"delta\":-10,\"reason\":\"damage\"}"
                                .formatted(sku)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedDelta").value(-5))
                .andExpect(jsonPath("$.clamped").value(true))
                .andExpect(jsonPath("$.newStockQuantity").value(0))
                .andExpect(jsonPath("$.reasonPersisted").value(false));

        // sku + wrong warehouse = no match (warehouse no longer ignored).
        mockMvc.perform(get("/api/v1/inventory/stock")
                        .param("sku", sku).param("warehouseId", "WH-ELSEWHERE"))
                .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get("/api/v1/inventory/stock")
                        .param("sku", sku).param("warehouseId", "WH-FIX"))
                .andExpect(jsonPath("$.items.length()").value(1));

        mockMvc.perform(get("/api/v1/inventory/alerts/low-stock"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.basis").value("reorderLevel"));
        mockMvc.perform(get("/api/v1/inventory/reports/valuation")
                        .param("valuationMethod", "LIFO"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void analyticsAreHonestAndBounded() throws Exception {
        MvcResult fulfilment = mockMvc.perform(get("/api/v1/analytics/fulfilment/metrics"))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(fulfilment).get("deliveryRate").isNumber()).isTrue();

        mockMvc.perform(get("/api/v1/analytics/payments/failure-analysis")
                        .param("fromDate", "2999-01-01").param("toDate", "2999-12-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalFailed").value(0))
                .andExpect(jsonPath("$.topReasons.length()").value(0))
                .andExpect(jsonPath("$.reasonBreakdownAvailable").value(false));

        MvcResult cohort = mockMvc.perform(get("/api/v1/analytics/customers/cohort-retention")
                        .param("cohortMonth", "2026-01").param("periods", "3"))
                .andExpect(status().isOk()).andReturn();
        assertThat(json(cohort).get("cohortSize").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(json(cohort).get("retentionByPeriod").size()).isEqualTo(3);

        MvcResult top = mockMvc.perform(get("/api/v1/analytics/products/top-selling")
                        .param("limit", "1000"))
                .andExpect(status().isOk()).andReturn();
        JsonNode products = json(top).get("products");
        assertThat(products.size()).isLessThanOrEqualTo(100);
        products.forEach(p -> assertThat(p.get("totalSold").asLong()).isPositive());
    }

    @Test
    void h2ConsoleOffAndHealthGroupsSplit() throws Exception {
        mockMvc.perform(get("/h2-console")).andExpect(status().isNotFound());
        // Downstream is dead in this context: liveness stays UP,
        // readiness (which includes the downstream check) is DOWN.
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"));
    }
}
