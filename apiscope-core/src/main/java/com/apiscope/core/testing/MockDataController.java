package com.apiscope.core.testing;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.aiservice.AiServiceException;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.peers.ServiceNames;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code POST /apiscope/api/testing/mock-data} — generates editable mock
 * inputs for one scanned endpoint. The client sends only method + path;
 * authoritative metadata comes from {@link EndpointRepository} and is
 * forwarded in full to the AI service, which is the only generator —
 * there is no fallback and no AI code in Java. This only returns
 * values, it never executes the endpoint. Rate-limited like chat
 * (deliberately not in the interceptor exclusions). Failures answer
 * {@code {error, kind}}: 503 {@code ai-service-unavailable} when the AI
 * service is down/disabled, otherwise the service's own error;
 * unknown endpoints stay 404 and rate limiting stays 429.
 */
@RestController
@RequestMapping("/apiscope/api/testing")
public class MockDataController {

    /** Matches the peer endpoint parser's path cap. */
    static final int MAX_PATH_LENGTH = 1000;

    private final EndpointRepository endpointRepository;
    private final AiServiceClient aiService;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;

    @Autowired
    public MockDataController(EndpointRepository endpointRepository,
                              AiServiceClient aiService,
                              ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this.endpointRepository = endpointRepository;
        this.aiService = aiService;
        this.aggregatedProvider = aggregatedProvider;
    }

    /** Compatibility constructor without the aggregated repository. */
    public MockDataController(EndpointRepository endpointRepository, AiServiceClient aiService) {
        this(endpointRepository, aiService, null);
    }

    @PostMapping("/mock-data")
    public ResponseEntity<?> mockData(@RequestBody(required = false) MockDataRequest request) {
        if (request != null && ((request.httpMethod() != null
                        && request.httpMethod().length() > 10)
                // Peer parser accepts paths up to 1000 chars; the mock-data
                // cap must not be stricter or peer endpoints with long
                // paths could never generate mock data.
                || (request.path() != null && request.path().length() > MAX_PATH_LENGTH)
                || (request.serviceName() != null
                        && request.serviceName().length() > 100))) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "httpMethod, path or serviceName is too long.",
                            "kind", "validation"));
        }
        if (request == null || isBlank(request.httpMethod()) || isBlank(request.path())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "httpMethod and path are required.",
                            "kind", "validation"));
        }
        Optional<ApiEndpointMetadata> endpoint = find(
                request.httpMethod().trim(), request.path().trim(),
                isBlank(request.serviceName()) ? null : request.serviceName().trim());
        if (endpoint.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error",
                    "No scanned endpoint matches that method and path. "
                            + "Refresh the endpoint list and pick an endpoint from it.",
                    "kind", "not-found"));
        }
        try {
            return ResponseEntity.ok(aiService.mockData(endpoint.get()));
        } catch (AiServiceException ex) {
            return ResponseEntity.status(ex.status())
                    .body(Map.of("error", ex.getMessage(), "kind", ex.kind()));
        }
    }

    /**
     * Exact method match first, then an unrestricted ({@code ANY})
     * mapping. With a service name, only that service is considered.
     * Without one, the local service wins when several services expose
     * the same method+path (local endpoints also come first in the
     * aggregated list, so single-service behaviour is unchanged).
     */
    private Optional<ApiEndpointMetadata> find(String method, String path,
                                               String serviceName) {
        var endpoints = endpointRepository.getScannedEndpoints();
        if (endpoints == null) return Optional.empty();
        List<ApiEndpointMetadata> scoped = serviceName == null ? endpoints
                : endpoints.stream()
                        .filter(e -> ServiceNames.same(e.serviceName(), serviceName))
                        .toList();
        Optional<ApiEndpointMetadata> exact = preferLocal(scoped.stream()
                .filter(e -> path.equals(e.path())
                        && method.equalsIgnoreCase(e.httpMethod()))
                .toList());
        if (exact.isPresent()) return exact;
        return preferLocal(scoped.stream()
                .filter(e -> path.equals(e.path())
                        && "ANY".equalsIgnoreCase(e.httpMethod()))
                .toList());
    }

    private Optional<ApiEndpointMetadata> preferLocal(
            List<ApiEndpointMetadata> matches) {
        if (matches.isEmpty()) return Optional.empty();
        String local = localServiceName();
        return matches.stream()
                .filter(e -> e.serviceName() == null || e.serviceName().isBlank()
                        || ServiceNames.same(e.serviceName(), local))
                .findFirst()
                .or(() -> Optional.of(matches.get(0)));
    }

    private String localServiceName() {
        if (aggregatedProvider != null) {
            try {
                AggregatedEndpointRepository aggregated =
                        aggregatedProvider.getIfAvailable();
                if (aggregated != null) return aggregated.localServiceName();
            } catch (RuntimeException ignored) {
                // Fall through to the unnamed-local default below.
            }
        }
        return ServiceNames.LOCAL;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
