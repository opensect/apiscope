package com.apiscope.core.testing;

import com.apiscope.core.testing.MockDataResponse.Values;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MockDataControllerTest {

    private final MockDataController controller = controllerWith(
            endpoint -> new MockDataResponse("llm", "groq", "generated",
                    new Values(Map.of("id", "1"), Map.of(), Map.of(), null)));

    private MockDataController controllerWith(MockDataPort port) {
        return new MockDataController(
                () -> List.of(MockDataTestSupport.createUserEndpoint(),
                        MockDataTestSupport.getUserEndpoint()),
                port);
    }

    @Test
    void knownEndpointReturnsValues() {
        ResponseEntity<?> response = controller.mockData(
                new MockDataRequest("get", "/api/users/{id}"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isInstanceOf(MockDataResponse.class);
    }

    @Test
    void unknownEndpointReturns404() {
        ResponseEntity<?> response = controller.mockData(
                new MockDataRequest("GET", "/api/unknown"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().toString()).contains("No scanned endpoint");
    }

    @Test
    void notConfiguredReturns503WithKind() {
        MockDataController failing = controllerWith(endpoint -> {
            throw new MockDataException(MockDataException.Kind.NOT_CONFIGURED,
                    "No LLM is configured. Set apiscope.llm.provider.");
        });

        ResponseEntity<?> response = failing.mockData(
                new MockDataRequest("GET", "/api/users/{id}"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isEqualTo(Map.of(
                "error", "No LLM is configured. Set apiscope.llm.provider.",
                "kind", "llm-not-configured"));
    }

    @Test
    void llmFailuresReturn502WithKind() {
        for (MockDataException.Kind kind : List.of(
                MockDataException.Kind.LLM_ERROR, MockDataException.Kind.LLM_INVALID)) {
            MockDataController failing = controllerWith(endpoint -> {
                throw new MockDataException(kind, "plain English failure");
            });

            ResponseEntity<?> response = failing.mockData(
                    new MockDataRequest("GET", "/api/users/{id}"));

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(response.getBody()).isEqualTo(Map.of(
                    "error", "plain English failure", "kind", kind.kind()));
        }
    }

    @Test
    void blankMethodOrPathReturns400() {
        assertThat(controller.mockData(null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.mockData(new MockDataRequest("", "/api/users/{id}"))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.mockData(new MockDataRequest("GET", " "))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void pathLongerThan500CharsIsAccepted() {
        // Peer parser accepts paths up to 1000 chars; mock-data must too.
        String longPath = "/api/" + "segment/".repeat(80) + "end";
        assertThat(longPath.length()).isGreaterThan(500);
        var endpoint = new com.apiscope.core.scanner.ApiEndpointMetadata(
                longPath, "GET", "C", "handle", "desc",
                List.of(), List.of(), List.of(), null, null);
        MockDataController longController = new MockDataController(
                () -> List.of(endpoint),
                e -> new MockDataResponse("llm", "groq", "generated",
                        new Values(Map.of(), Map.of(), Map.of(), null)));

        ResponseEntity<?> response = longController.mockData(
                new MockDataRequest("GET", longPath));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

}
