package com.apiscope.core.ingestor;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EndpointDocumentsServiceTest {

    private ApiEndpointMetadata endpoint(String service) {
        return new ApiEndpointMetadata("/api/users", "GET", "UserController",
                "com.example", "handleUsers", "List users",
                List.of(), List.of(), List.of(), null, List.of(), "UserResponse",
                false, false, service, List.of(), List.of(), List.of(), List.of());
    }

    @Test
    void sameMethodAndPathFromTwoServicesProduceTwoDocuments() {
        List<Document> documents = EndpointDocuments.toDocuments(
                List.of(endpoint("payments"), endpoint("billing")));

        assertThat(documents).hasSize(2);
        assertThat(documents).extracting(Document::getId).doesNotHaveDuplicates();
        assertThat(documents)
                .extracting(doc -> doc.getMetadata().get("serviceName"))
                .containsExactly("payments", "billing");
    }

    @Test
    void sameServiceNearDuplicatesStillCollapse() {
        List<Document> documents = EndpointDocuments.toDocuments(
                List.of(endpoint("billing"), endpoint(" Billing ")));

        assertThat(documents).hasSize(1);
    }

    @Test
    void blankServiceIsLocalInMetadataAndDocumentId() {
        Document blank = EndpointDocuments.toDocument(endpoint(null));
        Document local = EndpointDocuments.toDocument(endpoint("local"));

        assertThat(blank.getMetadata()).containsEntry("serviceName", "local");
        assertThat(blank.getId()).isEqualTo(local.getId());
        assertThat(blank.getText()).contains("Service          : local");
    }
}
