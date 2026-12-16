package com.apiscope.core.ingestor;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiScanCompletedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
abstract class ApiDocumentIngestorTestSupport {

    @Mock
    protected VectorStore vectorStore;

    @Mock
    protected ObjectProvider<VectorStore> vectorStoreProvider;

    protected ApiDocumentIngestor ingestor;

    @TempDir
    protected Path tempDir;

    @BeforeEach
    void setUp() {
        // Lenient: the no-vector-store test builds its own ingestor/provider,
        // so this stub is not invoked by every test.
        lenient().when(vectorStoreProvider.getIfAvailable()).thenReturn(vectorStore);
        ingestor = new ApiDocumentIngestor(vectorStoreProvider, properties());
    }

    protected ApiScopeProperties properties() {
        return new ApiScopeProperties(
                true, 5, null,
                tempDir.resolve("test-store.json").toString(),
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")), null
        );
    }

    protected static ApiEndpointMetadata userEndpoint() {
        return new ApiEndpointMetadata("/api/users", "GET", "UserController", "getUsers",
                "List users", List.of(), List.of(), List.of(), null, null);
    }

    protected ApiScanCompletedEvent eventWith(List<ApiEndpointMetadata> endpoints) {
        return new ApiScanCompletedEvent(this, endpoints);
    }
}
