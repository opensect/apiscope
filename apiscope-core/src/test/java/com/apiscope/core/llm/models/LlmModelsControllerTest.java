package com.apiscope.core.llm.models;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** HTTP shape of GET /apiscope/api/llm/models: success and {error, kind}. */
class LlmModelsControllerTest {

    @Test
    @DisplayName("success returns the catalogue payload unchanged")
    void success_returnsPayload() {
        LlmModelCatalogService service = mock(LlmModelCatalogService.class);
        var payload = new LlmModelsResponse("gemini", "gemini-4-hydrogen", null,
                List.of(new LlmModelInfo("gemini-4-hydrogen", "Gemini", null,
                        1048576, 8192, List.of("generateContent"),
                        true, false, true, false)));
        when(service.listModels("gemini", null)).thenReturn(payload);

        ResponseEntity<?> response = new LlmModelsController(service).models("gemini");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(payload);
    }

    @Test
    @DisplayName("catalogue failure maps to its status with {error, kind}, no key leakage")
    void failure_mapsToErrorKind() {
        LlmModelCatalogService service = mock(LlmModelCatalogService.class);
        when(service.listModels("gemini", null)).thenThrow(new ModelCatalogException(
                ModelCatalogException.Kind.KEY_REJECTED,
                "Gemini rejected the API key — check that the configured key "
                        + "is correct and active, then try again."));

        ResponseEntity<?> response = new LlmModelsController(service).models("gemini");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isInstanceOf(Map.class);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertThat(body.get("kind")).isEqualTo("llm-key-rejected");
        assertThat(String.valueOf(body.get("error"))).contains("rejected the API key");
    }

    @Test
    @DisplayName("POST with an entered key passes it to the catalogue and never echoes it")
    void postWithEnteredKey_passesKeyWithoutEchoing() {
        LlmModelCatalogService service = mock(LlmModelCatalogService.class);
        var payload = new LlmModelsResponse("gemini", null, null, List.of());
        when(service.listModels("gemini", "entered-secret-key")).thenReturn(payload);

        ResponseEntity<?> response = new LlmModelsController(service)
                .modelsWithEnteredKey(
                        new LlmModelsController.ModelsRequest("gemini", "entered-secret-key"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(response.getBody()))
                .doesNotContain("entered-secret-key");
        assertThat(new LlmModelsController.ModelsRequest("gemini", "entered-secret-key")
                .toString()).doesNotContain("entered-secret-key");
    }

    @Test
    @DisplayName("POST with an oversized entered key is a clean 400")
    void postWithOversizedKey_is400() {
        LlmModelCatalogService service = mock(LlmModelCatalogService.class);

        ResponseEntity<?> response = new LlmModelsController(service)
                .modelsWithEnteredKey(new LlmModelsController.ModelsRequest(
                        "gemini", "k".repeat(4097)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(String.valueOf(response.getBody())).doesNotContain("kkkk");
    }

    @Test
    @DisplayName("oversized provider parameter is a clean 400")
    void oversizedProvider_is400() {
        LlmModelCatalogService service = mock(LlmModelCatalogService.class);

        ResponseEntity<?> response =
                new LlmModelsController(service).models("x".repeat(51));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
