package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;

/**
 * {@code POST /apiscope/api/testing/mock-data} — generates editable mock
 * inputs for one scanned endpoint. The client sends only method + path;
 * authoritative metadata comes from {@link EndpointRepository}. This only
 * returns values, it never executes the endpoint. Rate-limited like chat
 * (deliberately not in the interceptor exclusions) because it can call an
 * LLM. The LLM is the only generator — there is no fallback: failures
 * answer {@code {error, kind}} with 503 {@code llm-not-configured} or
 * 502 {@code llm-error} / {@code llm-invalid}; unknown endpoints stay 404
 * and rate limiting stays 429.
 */
@RestController
@RequestMapping("/apiscope/api/testing")
public class MockDataController {

    private final EndpointRepository endpointRepository;
    private final MockDataPort mockDataPort;

    public MockDataController(EndpointRepository endpointRepository, MockDataPort mockDataPort) {
        this.endpointRepository = endpointRepository;
        this.mockDataPort = mockDataPort;
    }

    @PostMapping("/mock-data")
    public ResponseEntity<?> mockData(@RequestBody(required = false) MockDataRequest request) {
        if (request != null && ((request.httpMethod() != null
                        && request.httpMethod().length() > 10)
                || (request.path() != null && request.path().length() > 500))) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "httpMethod or path is too long."));
        }
        if (request == null || isBlank(request.httpMethod()) || isBlank(request.path())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "httpMethod and path are required."));
        }
        Optional<ApiEndpointMetadata> endpoint =
                find(request.httpMethod().trim(), request.path().trim());
        if (endpoint.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error",
                    "No scanned endpoint matches that method and path. "
                            + "Refresh the endpoint list and pick an endpoint from it."));
        }
        try {
            return ResponseEntity.ok(mockDataPort.generate(endpoint.get()));
        } catch (MockDataException ex) {
            return ResponseEntity.status(ex.kind().status())
                    .body(Map.of("error", ex.getMessage(), "kind", ex.kind().kind()));
        }
    }

    /** Exact method match first, then an unrestricted ({@code ANY}) mapping. */
    private Optional<ApiEndpointMetadata> find(String method, String path) {
        var endpoints = endpointRepository.getScannedEndpoints();
        Optional<ApiEndpointMetadata> exact = endpoints.stream()
                .filter(e -> path.equals(e.path())
                        && method.equalsIgnoreCase(e.httpMethod()))
                .findFirst();
        if (exact.isPresent()) return exact;
        return endpoints.stream()
                .filter(e -> path.equals(e.path())
                        && "ANY".equalsIgnoreCase(e.httpMethod()))
                .findFirst();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
