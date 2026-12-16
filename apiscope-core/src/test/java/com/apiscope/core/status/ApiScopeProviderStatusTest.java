package com.apiscope.core.status;

import com.apiscope.core.llm.LlmProviderInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Status endpoint: provider reporting and the exact JSON contract. */
class ApiScopeProviderStatusTest extends ApiScopeStatusTestSupport {

    @Test
    @DisplayName("GET /status JSON has exactly the contract keys, with nulls present")
    void status_jsonShape_matchesContractExactly() throws Exception {
        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, null, null, false),
                false, true, null, 2);

        JsonNode json = new ObjectMapper().readTree(
                new ObjectMapper().writeValueAsString(body));

        assertThat(fieldNames(json)).containsExactlyInAnyOrder(
                "backend", "endpointsScanned", "index", "llm", "embedding",
                "vectorStore", "adminTokenRequired", "tracing", "peers",
                "localServiceName", "protection");
        assertThat(fieldNames(json.get("index"))).containsExactlyInAnyOrder(
                "state", "indexedDocuments", "reindexInProgress", "lastError",
                "lastIndexedAt");
        assertThat(fieldNames(json.get("llm"))).containsExactlyInAnyOrder(
                "configured", "provider", "model", "apiKeyRequired", "apiKeyConfigured");
        assertThat(fieldNames(json.get("embedding"))).containsExactlyInAnyOrder(
                "configured", "provider", "model", "apiKeyRequired", "apiKeyConfigured");
        assertThat(fieldNames(json.get("vectorStore"))).containsExactly("configured");
        assertThat(fieldNames(json.get("tracing")))
                .containsExactlyInAnyOrder("enabled", "serviceName", "peerCount");
        assertThat(json.get("tracing").get("enabled").asBoolean()).isFalse();
        assertThat(json.get("tracing").get("peerCount").asInt()).isZero();
        assertThat(fieldNames(json.get("peers"))).containsExactlyInAnyOrder(
                "configured", "totalEndpoints", "peers");
        assertThat(json.get("peers").get("configured").asBoolean()).isFalse();
        assertThat(json.get("peers").get("totalEndpoints").asInt()).isZero();
        assertThat(json.get("peers").get("peers")).isEmpty();
        assertThat(json.get("localServiceName").asText()).isEqualTo("local");
        assertThat(fieldNames(json.get("protection"))).containsExactlyInAnyOrder(
                "mutatingEndpointsProtected", "adminTokenConfigured",
                "allowRemoteAdmin", "allowRemoteAccess");
        assertThat(json.get("protection").get("mutatingEndpointsProtected")
                .asBoolean()).isTrue();

        assertThat(json.get("backend").asText()).isEqualTo("ok");
        assertThat(json.get("endpointsScanned").asInt()).isEqualTo(2);
        assertThat(json.get("index").get("state").asText()).isEqualTo("empty");
        assertThat(json.get("index").get("indexedDocuments").asInt()).isZero();
        assertThat(json.get("index").get("reindexInProgress").asBoolean()).isFalse();
        assertThat(json.get("index").get("lastError").isNull()).isTrue();
        assertThat(json.get("index").get("lastIndexedAt").isNull()).isTrue();
        assertThat(json.get("llm").get("configured").asBoolean()).isFalse();
        assertThat(json.get("llm").get("provider").asText()).isEqualTo("host");
        assertThat(json.get("llm").get("model").isNull()).isTrue();
        assertThat(json.get("llm").get("apiKeyRequired").asBoolean()).isFalse();
        assertThat(json.get("llm").get("apiKeyConfigured").asBoolean()).isFalse();
        assertThat(json.get("embedding").get("configured").asBoolean()).isTrue();
        assertThat(json.get("embedding").get("provider").asText()).isEqualTo("host");
        assertThat(json.get("embedding").get("model").isNull()).isTrue();
        assertThat(json.get("vectorStore").get("configured").asBoolean()).isTrue();
        assertThat(json.get("adminTokenRequired").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("GET /status reports groq chat paired with ollama embedding")
    void status_reportsGroqChatWithOllamaEmbedding() {
        infoToReturn = new LlmProviderInfo(
                new LlmProviderInfo.Side("groq", "llama-3.3-70b-versatile", true, true),
                new LlmProviderInfo.Side("ollama", "nomic-embed-text", false, false));
        embeddingModelPresent = true;

        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, null, 3);

        assertThat(body.llm().configured()).isTrue();
        assertThat(body.llm().provider()).isEqualTo("groq");
        assertThat(body.llm().model()).isEqualTo("llama-3.3-70b-versatile");
        assertThat(body.llm().apiKeyRequired()).isTrue();
        assertThat(body.llm().apiKeyConfigured()).isTrue();
        assertThat(body.embedding().configured()).isTrue();
        assertThat(body.embedding().provider()).isEqualTo("ollama");
        assertThat(body.embedding().model()).isEqualTo("nomic-embed-text");
        assertThat(body.embedding().apiKeyRequired()).isFalse();
        assertThat(body.embedding().apiKeyConfigured()).isFalse();
    }

    @Test
    @DisplayName("GET /status reports selected gemini as not configured when key is missing")
    void status_reportsGeminiNotConfigured_whenKeyMissing() {
        infoToReturn = new LlmProviderInfo(
                new LlmProviderInfo.Side("gemini", "gemini-4-hydrogen", true, false),
                new LlmProviderInfo.Side("gemini", "gemini-embedding-001", true, false));

        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, "Embedding is not configured", null, false),
                false, false, null, 3);

        assertThat(body.llm().configured()).isFalse();
        assertThat(body.llm().provider()).isEqualTo("gemini");
        assertThat(body.llm().model()).isEqualTo("gemini-4-hydrogen");
        assertThat(body.llm().apiKeyRequired()).isTrue();
        assertThat(body.llm().apiKeyConfigured()).isFalse();
        assertThat(body.embedding().configured()).isFalse();
        assertThat(body.embedding().provider()).isEqualTo("gemini");
        assertThat(body.embedding().model()).isEqualTo("gemini-embedding-001");
        assertThat(body.embedding().apiKeyRequired()).isTrue();
        assertThat(body.embedding().apiKeyConfigured()).isFalse();
        assertThat(body.index().state()).isEqualTo("unavailable");
    }

    @Test
    @DisplayName("GET /status reports embedding configured from APIScope embedding model alone")
    void status_reportsEmbeddingConfigured_fromEmbeddingModelWithoutVectorStore() {
        infoToReturn = new LlmProviderInfo(
                new LlmProviderInfo.Side("groq", "llama-3.3-70b-versatile", true, true),
                new LlmProviderInfo.Side("ollama", "nomic-embed-text", false, false));
        embeddingModelPresent = true;

        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, null, null, false),
                true, false, null, 3);

        assertThat(body.embedding().configured()).isTrue();
        assertThat(body.vectorStore().configured()).isFalse();
        assertThat(body.index().state()).isEqualTo("unavailable");
    }

}
