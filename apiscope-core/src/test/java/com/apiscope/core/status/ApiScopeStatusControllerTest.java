package com.apiscope.core.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Status endpoint: AI blocks sourced from the AI service's index
 * snapshot; backend stays "ok" when the service is down or disabled.
 */
class ApiScopeStatusControllerTest extends ApiScopeStatusTestSupport {

    @Test
    @DisplayName("GET /status reports ready index and providers from the AI service")
    void status_reportsReady() {
        indexBody = readyIndex(3);
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.backend()).isEqualTo("ok");
        assertThat(body.endpointsScanned()).isEqualTo(3);
        assertThat(body.index().state()).isEqualTo("ready");
        assertThat(body.index().indexedDocuments()).isEqualTo(3);
        assertThat(body.index().reindexInProgress()).isFalse();
        assertThat(body.index().lastError()).isNull();
        assertThat(body.index().lastIndexedAt()).isEqualTo(INDEXED_AT);
        assertThat(body.llm().configured()).isTrue();
        assertThat(body.llm().provider()).isEqualTo("groq");
        assertThat(body.llm().model()).isEqualTo("llama-3.3-70b-versatile");
        assertThat(body.llm().apiKeyRequired()).isTrue();
        assertThat(body.llm().apiKeyConfigured()).isTrue();
        assertThat(body.embedding().configured()).isTrue();
        assertThat(body.embedding().provider()).isEqualTo("ollama");
        assertThat(body.embedding().model()).isEqualTo("nomic-embed-text");
        assertThat(body.embedding().apiKeyRequired()).isFalse();
        assertThat(body.vectorStore().configured()).isTrue();
        assertThat(body.aiService().enabled()).isTrue();
        assertThat(body.aiService().reachable()).isTrue();
        assertThat(body.adminTokenRequired()).isFalse();
    }

    @Test
    @DisplayName("GET /status stays ready with lastError after a later reindex fails")
    void status_staysReadyWithLastError() {
        indexBody = index("ready", 3, INDEX_ERROR, INDEXED_AT,
                "groq", "llama-3.3-70b-versatile", true,
                "ollama", "nomic-embed-text", false);
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.index().state()).isEqualTo("ready");
        assertThat(body.index().lastError()).isEqualTo(INDEX_ERROR);
        assertThat(body.index().lastIndexedAt()).isEqualTo(INDEXED_AT);
    }

    @Test
    @DisplayName("GET /status reports indexing while the AI service indexes")
    void status_reportsIndexing() {
        indexBody = index("indexing", 3, null, INDEXED_AT,
                "ollama", "llama3.2", false,
                "ollama", "nomic-embed-text", false);
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.index().state()).isEqualTo("indexing");
        assertThat(body.index().reindexInProgress()).isTrue();
        assertThat(body.llm().configured()).isTrue();
        assertThat(body.llm().apiKeyRequired()).isFalse();
    }

    @Test
    @DisplayName("GET /status reports failed/empty states from the AI service")
    void status_reportsFailedAndEmpty() {
        indexBody = index("failed", 0, INDEX_ERROR, null,
                "groq", "llama-3.3-70b-versatile", true,
                "ollama", "nomic-embed-text", false);
        ApiScopeStatusResponse failed = body(null, 3);
        assertThat(failed.index().state()).isEqualTo("failed");
        assertThat(failed.index().indexedDocuments()).isZero();
        assertThat(failed.index().lastError()).isEqualTo(INDEX_ERROR);
        assertThat(failed.index().lastIndexedAt()).isNull();

        indexBody = index("empty", 0, null, null,
                null, null, false, null, null, false);
        ApiScopeStatusResponse empty = body(null, 0);
        assertThat(empty.index().state()).isEqualTo("empty");
        assertThat(empty.llm().configured()).isFalse();
        assertThat(empty.llm().provider()).isNull();
        assertThat(empty.embedding().configured()).isFalse();
    }

    @Test
    @DisplayName("GET /status: cloud provider without a key is not configured")
    void status_missingKeyNotConfigured() {
        indexBody = index("empty", 0, null, null,
                "gemini", "gemini-embedding-001", false,
                "gemini", "gemini-embedding-001", false);
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.llm().configured()).isFalse();
        assertThat(body.llm().provider()).isEqualTo("gemini");
        assertThat(body.llm().apiKeyRequired()).isTrue();
        assertThat(body.llm().apiKeyConfigured()).isFalse();
        assertThat(body.embedding().configured()).isFalse();
    }

    @Test
    @DisplayName("GET /status: service configured flag wins (chat-only embedding provider)")
    void status_serviceConfiguredFlagWins() {
        indexBody = index("failed", 0, INDEX_ERROR, null,
                "groq", "llama-3.3-70b-versatile", true,
                "groq", null, true);
        // Groq has a key but no embeddings API: the AI service says
        // configured=false for that side and Java must believe it.
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                indexBody.get("embedding")).put("configured", false);
        ApiScopeStatusResponse body = body(null, 3);
        assertThat(body.llm().configured()).isTrue();
        assertThat(body.embedding().configured()).isFalse();
        assertThat(body.vectorStore().configured()).isTrue();
    }

    @Test
    @DisplayName("GET /status: AI service down -> unavailable AI, backend ok")
    void status_aiServiceDown() {
        indexBody = null;
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.backend()).isEqualTo("ok");
        assertThat(body.endpointsScanned()).isEqualTo(3);
        assertThat(body.index().state()).isEqualTo("unavailable");
        assertThat(body.index().indexedDocuments()).isZero();
        assertThat(body.index().lastError()).isEqualTo(unreachableError);
        assertThat(body.llm().configured()).isFalse();
        assertThat(body.llm().provider()).isNull();
        assertThat(body.embedding().configured()).isFalse();
        assertThat(body.vectorStore().configured()).isFalse();
        assertThat(body.aiService().enabled()).isTrue();
        assertThat(body.aiService().reachable()).isFalse();
    }

    @Test
    @DisplayName("GET /status: AI service disabled -> unavailable AI, backend ok")
    void status_aiServiceDisabled() {
        aiEnabled = false;
        indexBody = null;
        unreachableError = "AI features are turned off in this app.";
        ApiScopeStatusResponse body = body(null, 3);

        assertThat(body.backend()).isEqualTo("ok");
        assertThat(body.index().state()).isEqualTo("unavailable");
        assertThat(body.index().lastError()).contains("turned off");
        assertThat(body.aiService().enabled()).isFalse();
        assertThat(body.aiService().reachable()).isFalse();
    }

    @Test
    @DisplayName("GET /status JSON keeps the frontend shape plus aiService")
    void status_jsonShape() throws Exception {
        indexBody = readyIndex(1);
        String json = new ObjectMapper().writeValueAsString(body(null, 1));
        var node = new ObjectMapper().readTree(json);

        assertThat(fieldNames(node)).containsExactlyInAnyOrder(
                "backend", "endpointsScanned", "index", "llm", "embedding",
                "vectorStore", "adminTokenRequired", "tracing", "peers",
                "localServiceName", "protection", "aiService");
        assertThat(fieldNames(node.get("index"))).containsExactlyInAnyOrder(
                "state", "indexedDocuments", "reindexInProgress",
                "lastError", "lastIndexedAt");
        assertThat(fieldNames(node.get("llm"))).containsExactlyInAnyOrder(
                "configured", "provider", "model", "apiKeyRequired",
                "apiKeyConfigured");
        assertThat(fieldNames(node.get("aiService")))
                .containsExactlyInAnyOrder("enabled", "reachable", "mode",
                        "state", "message", "metrics");
        // No key material anywhere in the payload.
        assertThat(json).doesNotContain("apiKey\"").doesNotContain("token\"");
    }

    @Test
    @DisplayName("GET /status reports adminTokenRequired only for a non-blank token")
    void status_adminTokenRequired() {
        indexBody = readyIndex(3);
        assertThat(body("test-token", 3).adminTokenRequired()).isTrue();
        assertThat(body(null, 3).adminTokenRequired()).isFalse();
        assertThat(body("   ", 3).adminTokenRequired()).isFalse();
    }
}
