package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.ModelCatalogException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Upstream status → plain-English error mapping. Tested at the mapping
 * seam (plus the malformed-URL path, which needs no socket) so the suite
 * never depends on network access. Messages must never echo an upstream
 * body or the API key.
 */
class ModelCatalogHttpTest {

    @Test
    @DisplayName("HTTP 200 is not a failure")
    void ok_noFailure() {
        assertThat(ModelCatalogHttp.failureForStatus(200, "Gemini")).isNull();
    }

    @Test
    @DisplayName("401/403 map to key-rejected naming the provider")
    void authFailure_keyRejected() {
        for (int code : new int[]{401, 403}) {
            ModelCatalogException failure =
                    ModelCatalogHttp.failureForStatus(code, "Gemini");
            assertThat(failure.kind())
                    .isEqualTo(ModelCatalogException.Kind.KEY_REJECTED);
            assertThat(failure.getMessage())
                    .contains("Gemini rejected the API key")
                    .doesNotContain("secret");
        }
    }

    @Test
    @DisplayName("429 and 5xx map to upstream-error with a retry hint")
    void upstreamFailure_mapsToUpstreamError() {
        ModelCatalogException rateLimited =
                ModelCatalogHttp.failureForStatus(429, "Groq");
        assertThat(rateLimited.kind())
                .isEqualTo(ModelCatalogException.Kind.UPSTREAM_ERROR);
        assertThat(rateLimited.getMessage()).contains("rate-limited");

        ModelCatalogException serverError =
                ModelCatalogHttp.failureForStatus(503, "Groq");
        assertThat(serverError.kind())
                .isEqualTo(ModelCatalogException.Kind.UPSTREAM_ERROR);
        assertThat(serverError.getMessage()).contains("HTTP 503");
    }

    @Test
    @DisplayName("malformed configured base URL is a configuration error")
    void malformedUrl_notConfigured() {
        assertThatThrownBy(() -> ModelCatalogHttp.jdk().get(
                "ht tp://not a url", Map.of(), 5, "Gemini"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("apiscope.llm.base-url")
                .extracting(ex -> ((ModelCatalogException) ex).kind())
                .isEqualTo(ModelCatalogException.Kind.NOT_CONFIGURED);
    }

    @Test
    @DisplayName("400 is not blamed on the key")
    void badRequest_notKeyRejected() {
        ModelCatalogException failure =
                ModelCatalogHttp.failureForStatus(400, "Gemini");
        assertThat(failure.kind())
                .isEqualTo(ModelCatalogException.Kind.UPSTREAM_ERROR);
        assertThat(failure.getMessage()).contains("HTTP 400")
                .contains("apiscope.llm.base-url");
    }

    @Test
    @DisplayName("CRLF key and non-positive timeout are configuration errors")
    void invalidKeyAndTimeout_notConfigured() {
        assertThatThrownBy(() -> ModelCatalogHttp.jdk().get(
                "https://example.com/models",
                Map.of("x-goog-api-key", "bad\r\nkey"), 5, "Gemini"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("API key")
                .hasMessageContaining("line breaks");
        assertThatThrownBy(() -> ModelCatalogHttp.jdk().get(
                "https://example.com/models", Map.of(), 0, "Gemini"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("models-timeout-seconds");
    }

    @Test
    @DisplayName("oversized catalogue body is capped while streaming")
    void oversizedBody_capped() {
        byte[] body = new byte[ModelCatalogHttp.MAX_RESPONSE_BYTES + 100];
        java.util.Arrays.fill(body, (byte) 'x');
        assertThatThrownBy(() -> ModelCatalogHttp.readCapped(
                new java.io.ByteArrayInputStream(body), "Gemini"))
                .isInstanceOf(ModelCatalogException.class)
                .hasMessageContaining("too large");
    }
}
