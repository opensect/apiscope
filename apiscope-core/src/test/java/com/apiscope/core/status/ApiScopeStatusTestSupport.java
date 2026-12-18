package com.apiscope.core.status;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Shared mock wiring for status endpoint tests: the AI blocks come from
 * a mocked {@link AiServiceClient} index snapshot (the Python service's
 * {@code GET /internal/v1/index} body), everything else is local.
 */
@ExtendWith(MockitoExtension.class)
abstract class ApiScopeStatusTestSupport {

    protected static final String INDEXED_AT = "2026-12-16T05:37:04Z";
    protected static final String INDEX_ERROR =
            "Indexing failed in the AI service.";

    @Mock
    private EndpointRepository endpointRepository;

    @Mock
    private AiServiceClient aiService;

    /** Index body the controller sees; null = service unreachable. */
    protected ObjectNode indexBody;
    protected boolean aiEnabled = true;
    protected String unreachableError =
            "The APIScope AI service is not reachable right now.";

    protected ApiScopeStatusResponse body(String adminToken,
                                          int endpointsScanned) {
        when(endpointRepository.getScannedEndpoints())
                .thenReturn(endpoints(endpointsScanned));
        boolean reachable = indexBody != null;
        when(aiService.indexSnapshot()).thenReturn(
                new AiServiceClient.IndexSnapshot(aiEnabled, reachable,
                        indexBody, reachable ? null : unreachableError));
        ResponseEntity<ApiScopeStatusResponse> response =
                new ApiScopeStatusController(endpointRepository, aiService,
                        properties(adminToken), null).status();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return Objects.requireNonNull(response.getBody());
    }

    /** A reachable index body with the given state/providers. */
    protected static ObjectNode index(String state, int documentCount,
                                      String error, String lastIndexedAt,
                                      String chatProvider, String chatModel,
                                      boolean chatKeyConfigured,
                                      String embeddingProvider,
                                      String embeddingModel,
                                      boolean embeddingKeyConfigured) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode node = mapper.createObjectNode();
        node.put("state", state);
        node.put("documentCount", documentCount);
        if (error == null) node.putNull("error"); else node.put("error", error);
        if (lastIndexedAt == null) node.putNull("lastIndexedAt");
        else node.put("lastIndexedAt", lastIndexedAt);
        node.set("chat", side(mapper, chatProvider, chatModel,
                chatKeyConfigured));
        node.set("embedding", side(mapper, embeddingProvider,
                embeddingModel, embeddingKeyConfigured));
        return node;
    }

    /** Ready index: Groq chat (key set) + Ollama embeddings. */
    protected static ObjectNode readyIndex(int documentCount) {
        return index("ready", documentCount, null, INDEXED_AT,
                "groq", "llama-3.3-70b-versatile", true,
                "ollama", "nomic-embed-text", false);
    }

    private static ObjectNode side(ObjectMapper mapper, String provider,
                                   String model, boolean keyConfigured) {
        ObjectNode side = mapper.createObjectNode();
        if (provider == null) side.putNull("provider");
        else side.put("provider", provider);
        if (model == null) side.putNull("model");
        else side.put("model", model);
        side.put("keyConfigured", keyConfigured);
        side.put("source", "environment");
        return side;
    }

    private static List<ApiEndpointMetadata> endpoints(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> new ApiEndpointMetadata(
                        "/api/items/" + i, "GET", "ItemController", "getItem" + i,
                        "Get item " + i, List.of(), List.of(), List.of(), null, null))
                .toList();
    }

    private static ApiScopeProperties properties(String adminToken) {
        return new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")),
                adminToken
        );
    }

    protected static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
