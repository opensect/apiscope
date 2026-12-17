package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogException;
import com.apiscope.core.llm.models.ModelCatalogRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Gemini catalogue: native endpoint derivation, x-goog-api-key header,
 * pagination merge and cap. Transport is a fake — no network, no real key.
 */
class GeminiModelCatalogTest {

    private static final String PAGE_1 = """
            {"models":[
              {"name":"models/gemini-4-hydrogen","displayName":"Gemini 4 Hydrogen",
               "description":"Fast chat model","inputTokenLimit":1048576,
               "outputTokenLimit":8192,
               "supportedGenerationMethods":["generateContent","countTokens"]},
              {"name":"models/gemini-embedding-001","displayName":"Gemini Embedding",
               "inputTokenLimit":2048,"outputTokenLimit":1,
               "supportedGenerationMethods":["embedContent"]}
            ],"nextPageToken":"tok/2"}""";

    private static final String PAGE_2 = """
            {"models":[
              {"name":"models/gemini-legacy","supportedGenerationMethods":["generateMessage"]}
            ]}""";

    @Test
    @DisplayName("pages merge, key goes in header, page token is URL-encoded")
    void pagination_mergesAllPages() {
        List<String> urls = new ArrayList<>();
        List<Map<String, String>> headersSeen = new ArrayList<>();
        ModelCatalogHttp http = (url, headers, timeout, label) -> {
            urls.add(url);
            headersSeen.add(headers);
            return urls.size() == 1 ? PAGE_1 : PAGE_2;
        };
        var catalog = new GeminiModelCatalog(http, new GeminiModelsParser());

        List<LlmModelInfo> models = catalog.listModels(new ModelCatalogRequest(
                "https://generativelanguage.googleapis.com/v1beta/openai/",
                "secret-key", 10, 2));

        assertThat(models).extracting(LlmModelInfo::id).containsExactly(
                "gemini-4-hydrogen", "gemini-embedding-001", "gemini-legacy");
        assertThat(urls).containsExactly(
                "https://generativelanguage.googleapis.com/v1beta/models?pageSize=2",
                "https://generativelanguage.googleapis.com/v1beta/models"
                        + "?pageSize=2&pageToken=tok%2F2");
        assertThat(headersSeen).allSatisfy(headers ->
                assertThat(headers).containsEntry("x-goog-api-key", "secret-key"));
        assertThat(urls.toString()).doesNotContain("secret-key");

        LlmModelInfo chat = models.get(0);
        assertThat(chat.displayName()).isEqualTo("Gemini 4 Hydrogen");
        assertThat(chat.inputTokenLimit()).isEqualTo(1048576);
        assertThat(chat.outputTokenLimit()).isEqualTo(8192);
        assertThat(chat.chat()).isTrue();
        assertThat(chat.embedding()).isFalse();
        assertThat(models.get(1).embedding()).isTrue();
        assertThat(models.get(1).chat()).isFalse();
        assertThat(models.get(2).chat()).isTrue(); // generateMessage counts as chat
        assertThat(models.get(2).displayName()).isEqualTo("gemini-legacy");
        assertThat(models.get(2).inputTokenLimit()).isNull();
    }

    @Test
    @DisplayName("native endpoint derivation handles openai/native/root base URLs")
    void endpointDerivation() {
        assertThat(GeminiModelCatalog.nativeModelsEndpoint(
                "https://generativelanguage.googleapis.com/v1beta/openai/"))
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/models");
        assertThat(GeminiModelCatalog.nativeModelsEndpoint(
                "https://generativelanguage.googleapis.com/v1beta"))
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/models");
        assertThat(GeminiModelCatalog.nativeModelsEndpoint(
                "https://generativelanguage.googleapis.com"))
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/models");
        assertThat(GeminiModelCatalog.nativeModelsEndpoint("http://localhost:9999/proxy/"))
                .isEqualTo("http://localhost:9999/proxy/v1beta/models");
    }

    @Test
    @DisplayName("endless pagination stops at the page cap with a plain-English error")
    void paginationCap_stops() {
        ModelCatalogHttp http = (url, headers, timeout, label) ->
                "{\"models\":[],\"nextPageToken\":\"again\"}";
        var catalog = new GeminiModelCatalog(http, new GeminiModelsParser());

        assertThatThrownBy(() -> catalog.listModels(new ModelCatalogRequest(
                "https://example.test/v1beta/openai/", "k", 5, 100)))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("models-page-size");
    }

    @Test
    @DisplayName("parser skips nameless entries and tolerates unknown/missing fields")
    void parser_defensive() {
        var parser = new GeminiModelsParser();
        GeminiModelsParser.Page page = parser.parsePage("""
                {"models":[
                  {"displayName":"No name here"},
                  {"name":"models/"},
                  {"name":"plain-id","futureField":{"x":1},
                   "supportedGenerationMethods":["countTokens",42,""]},
                  "not-an-object"
                ],"nextPageToken":""}""");

        assertThat(page.models()).hasSize(1);
        assertThat(page.models().get(0).id()).isEqualTo("plain-id");
        assertThat(page.models().get(0).chat()).isFalse();
        assertThat(page.models().get(0).embedding()).isFalse();
        assertThat(page.models().get(0).supportedMethods()).containsExactly("countTokens");
        assertThat(page.nextPageToken()).isNull();
    }

    @Test
    @DisplayName("malformed upstream JSON is an upstream error, not a crash")
    void parser_malformedJson() {
        var parser = new GeminiModelsParser();
        assertThatThrownBy(() -> parser.parsePage("<html>oops</html>"))
                .isInstanceOf(ModelCatalogException.class)
                .extracting(ex -> ((ModelCatalogException) ex).kind())
                .isEqualTo(ModelCatalogException.Kind.UPSTREAM_ERROR);
    }

    @Test
    @DisplayName("null API key is a plain not-configured error, never an NPE")
    void nullKey_notConfigured() {
        var catalog = new GeminiModelCatalog(
                (url, headers, timeout, label) -> {
                    throw new AssertionError("must not call upstream");
                }, new GeminiModelsParser());
        assertThatThrownBy(() -> catalog.listModels(new ModelCatalogRequest(
                "https://generativelanguage.googleapis.com/v1beta/openai/",
                null, 10, 100)))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("GEMINI_API_KEY");
    }

    @Test
    @DisplayName("pagination shares one overall deadline")
    void pagination_overallDeadline() {
        java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        ModelCatalogHttp http = (url, headers, timeout, label) -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(600);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "{\"models\":[],\"nextPageToken\":\"next\"}";
        };
        var catalog = new GeminiModelCatalog(http, new GeminiModelsParser());
        assertThatThrownBy(() -> catalog.listModels(new ModelCatalogRequest(
                "https://generativelanguage.googleapis.com/v1beta/openai/",
                "secret-key", 1, 100)))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("timed out");
        assertThat(calls.get()).isLessThan(GeminiModelCatalog.MAX_PAGES);
    }
}
