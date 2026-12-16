package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.apiscope.core.testing.MockDataResponse.Values;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Mock-data completeness for nested structures — the strict no-fallback
 * rule: nested objects and arrays must be fully populated, headers are
 * exempt, and unknown-shape bodies accept any non-empty object.
 */
class MockCompletenessNestedTest {

    private static final RequestBodyField ADDRESS = new RequestBodyField(
            "address", "Address", List.of(
                    new RequestBodyField("city", "String"),
                    new RequestBodyField("zip", "String")));
    private static final RequestBodyField ITEMS = new RequestBodyField(
            "items", "List<Item>", List.of(
                    new RequestBodyField("sku", "String"),
                    new RequestBodyField("quantity", "int")));
    private static final RequestBodyField NAME = new RequestBodyField("name", "String");

    private static ApiEndpointMetadata endpoint(List<RequestBodyField> fields) {
        return new ApiEndpointMetadata("/api/orders/{id}", "POST", "OrderController",
                "com.example", "create", "Create order",
                List.of("id"), List.of("tenant"), List.of("dryRun"),
                "CreateOrder", fields, "Order");
    }

    private static Values values(Map<String, Object> body) {
        return new Values(Map.of("id", "42"), Map.of("tenant", "acme", "dryRun", false),
                Map.of(), body);
    }

    @Test
    @DisplayName("fully populated nested object and array of objects is complete")
    void nestedComplete() {
        Values values = values(Map.of(
                "name", "Ada",
                "address", Map.of("city", "Chennai", "zip", "600001"),
                "items", List.of(Map.of("sku", "A-1", "quantity", 2),
                        Map.of("sku", "B-2", "quantity", 1))));

        assertThat(MockCompleteness.isComplete(values,
                endpoint(List.of(NAME, ADDRESS, ITEMS)))).isTrue();
    }

    @Test
    @DisplayName("missing nested field, empty array, incomplete array item, blank string all fail")
    void nestedIncompleteVariants() {
        ApiEndpointMetadata endpoint = endpoint(List.of(NAME, ADDRESS, ITEMS));
        Map<String, Object> goodAddress = Map.of("city", "Chennai", "zip", "600001");
        Map<String, Object> goodItems = Map.of("items",
                List.of(Map.of("sku", "A-1", "quantity", 2)));

        assertThat(MockCompleteness.isComplete(values(Map.of(
                "name", "Ada", "address", Map.of("city", "Chennai"),
                "items", goodItems.get("items"))), endpoint)).isFalse();
        assertThat(MockCompleteness.isComplete(values(Map.of(
                "name", "Ada", "address", goodAddress, "items", List.of())),
                endpoint)).isFalse();
        assertThat(MockCompleteness.isComplete(values(Map.of(
                "name", "Ada", "address", goodAddress,
                "items", List.of(Map.of("sku", "A-1")))), endpoint)).isFalse();
        assertThat(MockCompleteness.isComplete(values(Map.of(
                "name", "  ", "address", goodAddress,
                "items", goodItems.get("items"))), endpoint)).isFalse();
        assertThat(MockCompleteness.isComplete(values(Map.of(
                "name", "Ada", "address", "not-an-object",
                "items", goodItems.get("items"))), endpoint)).isFalse();
    }

    @Test
    @DisplayName("missing optional query param or path param is incomplete; headers exempt")
    void paramsRequiredHeadersExempt() {
        ApiEndpointMetadata endpoint = endpoint(List.of(NAME));
        Map<String, Object> body = Map.of("name", "Ada");

        assertThat(MockCompleteness.isComplete(new Values(
                Map.of("id", "42"), Map.of("tenant", "acme"), Map.of(), body),
                endpoint)).isFalse(); // optional dryRun missing
        assertThat(MockCompleteness.isComplete(new Values(
                Map.of(), Map.of("tenant", "acme", "dryRun", true), Map.of(), body),
                endpoint)).isFalse(); // path id missing
        assertThat(MockCompleteness.isComplete(values(body), endpoint)).isTrue();
    }

    @Test
    @DisplayName("unknown-shape body (no known fields) accepts any non-empty object only")
    void unknownShapeBody() {
        ApiEndpointMetadata endpoint = endpoint(List.of());

        assertThat(MockCompleteness.isComplete(
                values(Map.of("anything", 1)), endpoint)).isTrue();
        assertThat(MockCompleteness.isComplete(values(Map.of()), endpoint)).isFalse();
        assertThat(MockCompleteness.isComplete(
                new Values(Map.of("id", "42"),
                        Map.of("tenant", "acme", "dryRun", true), Map.of(), null),
                endpoint)).isFalse();
    }

    @Test
    @DisplayName("endpoint without a body needs no body values")
    void noBodyEndpoint() {
        ApiEndpointMetadata endpoint = new ApiEndpointMetadata(
                "/api/orders/{id}", "GET", "OrderController", "com.example",
                "get", "Get order", List.of("id"), List.of(), List.of(),
                null, List.of(), "Order");

        assertThat(MockCompleteness.isComplete(new Values(
                Map.of("id", "42"), Map.of(), Map.of(), null), endpoint)).isTrue();
    }
}
