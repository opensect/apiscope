package com.apiscope.core.aiservice;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Endpoint document production stays Java-side: structured text,
 * deterministic IDs, near-duplicate collapsing, stable fingerprint.
 */
class EndpointDocumentsTest {

    private static ApiEndpointMetadata endpoint(String service, String path,
                                                String controller) {
        return new ApiEndpointMetadata(path, "GET", controller,
                "com.example", "handle", "List things",
                List.of(), List.of(), List.of(), null, List.of(),
                "ThingResponse", false, false, service,
                List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("document carries structured text and metadata")
    void documentShape() {
        var document = EndpointDocuments.toDocument(
                endpoint("payments", "/api/users", "UserController"));

        assertThat(document.text()).contains("[GET] /api/users");
        assertThat(document.text()).contains("Service          : payments");
        assertThat(document.metadata())
                .containsEntry("path", "/api/users")
                .containsEntry("httpMethod", "GET")
                .containsEntry("serviceName", "payments")
                .containsEntry("controller", "UserController");
    }

    @Test
    @DisplayName("IDs are deterministic and service-scoped")
    void deterministicIds() {
        var a = endpoint("payments", "/api/users", "UserController");
        var same = endpoint("payments", "/api/users", "UserController");
        var otherService = endpoint("billing", "/api/users", "UserController");
        var blankService = endpoint(null, "/api/users", "UserController");
        var localService = endpoint("local", "/api/users", "UserController");

        assertThat(EndpointDocuments.documentId(a))
                .isEqualTo(EndpointDocuments.documentId(same))
                .isNotEqualTo(EndpointDocuments.documentId(otherService));
        assertThat(EndpointDocuments.documentId(blankService))
                .isEqualTo(EndpointDocuments.documentId(localService));
    }

    @Test
    @DisplayName("near-duplicates collapse per service, never across services")
    void dedupe() {
        var documents = EndpointDocuments.toDocuments(List.of(
                endpoint("payments", "/api/users", "UserController"),
                endpoint("payments", "/api/users", "OtherController"),
                endpoint("billing", "/api/users", "UserController")));

        assertThat(documents).hasSize(2);
    }

    @Test
    @DisplayName("fingerprint is stable for a set and changes with content")
    void fingerprint() {
        var first = EndpointDocuments.toDocuments(List.of(
                endpoint("payments", "/api/users", "UserController"),
                endpoint("billing", "/api/invoices", "InvoiceController")));
        var reordered = EndpointDocuments.toDocuments(List.of(
                endpoint("billing", "/api/invoices", "InvoiceController"),
                endpoint("payments", "/api/users", "UserController")));
        var changed = EndpointDocuments.toDocuments(List.of(
                endpoint("payments", "/api/users", "UserController")));

        assertThat(EndpointDocuments.fingerprint(first))
                .isEqualTo(EndpointDocuments.fingerprint(reordered))
                .isNotEqualTo(EndpointDocuments.fingerprint(changed));
        assertThat(EndpointDocuments.fingerprint(List.of())).isNotBlank();
    }
}
