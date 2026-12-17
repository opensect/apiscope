package com.apiscope.flow.serializer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TraceSerializerRedactionTest {

    private final TraceSerializer serializer =
            new TraceSerializer(new ObjectMapper());

    record Login(String username, String password, int tokenCount) {
    }

    @Test
    void secretFieldsDroppedFromObjectsAndMaps() {
        String json = serializer.serializeValue(
                new Login("ada", "hunter2-secret", 3));
        assertThat(json).contains("ada").contains("tokenCount")
                .doesNotContain("hunter2-secret").doesNotContain("password");

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("apiKey", "sk-live-secret");
        map.put("nested", Map.of("accessToken", "tok-secret", "ok", "visible"));
        String mapJson = serializer.serializeValue(map);
        assertThat(mapJson).contains("visible")
                .doesNotContain("sk-live-secret")
                .doesNotContain("tok-secret");
    }

    @Test
    void secretNamedArgumentAndResultRedacted() {
        String args = serializer.serializeArgs(
                new Object[]{"ada", "hunter2-secret"},
                new String[]{"username", "password"});
        assertThat(args).contains("ada").contains("***")
                .doesNotContain("hunter2-secret");

        assertThat(serializer.serializeValue("tok-secret", "getAccessToken"))
                .isEqualTo("\"***\"");
        // Measure names are not secrets.
        assertThat(serializer.serializeValue(7, "getTokenCount"))
                .isEqualTo("7");
    }

    @Test
    void bearerAndErrorSecretsRedacted() {
        assertThat(serializer.serializeValue("Bearer abc.def-123"))
                .doesNotContain("abc.def-123");
        String error = serializer.buildErrorMessage(
                new IllegalStateException("login failed password=hunter2-secret"));
        assertThat(error).doesNotContain("hunter2-secret");
    }

    @Test
    void hugeValueBoundedDuringSerialization() {
        String huge = "x".repeat(1_000_000);
        String json = serializer.serializeValue(Map.of("data", huge));
        assertThat(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(2048);
        assertThat(json).contains("[truncated]");
    }
}
