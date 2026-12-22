package com.apiscope.flow.serializer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OneShotAndRedactionTest {

    private final TraceSerializer serializer =
            new TraceSerializer(new ObjectMapper());

    record Holder(String name, Stream<String> stream, Iterator<String> iterator) {}

    @Test
    void oneShotValuesAreNotConsumed() {
        Stream<String> stream = Stream.of("a", "b");
        assertThat(serializer.serializeValue(stream))
                .contains("not captured");
        // Still usable by the host afterwards.
        assertThat(stream.toList()).containsExactly("a", "b");

        Iterator<String> iterator = List.of("x", "y").iterator();
        assertThat(serializer.serializeValue(iterator)).contains("not captured");
        assertThat(iterator.next()).isEqualTo("x");

        assertThat(serializer.serializeValue(
                new ByteArrayInputStream("secret".getBytes())))
                .contains("not captured").doesNotContain("secret");
        assertThat(serializer.serializeValue(new StringReader("secret")))
                .contains("not captured").doesNotContain("secret");
    }

    @Test
    void nestedOneShotValuesAreNotConsumed() {
        Stream<String> stream = Stream.of("keep");
        Iterator<String> iterator = List.of("keep2").iterator();
        String json = serializer.serializeValue(
                new Holder("ada", stream, iterator));
        assertThat(json).contains("ada").contains("not captured");
        assertThat(stream.toList()).containsExactly("keep");
        assertThat(iterator.next()).isEqualTo("keep2");

        Stream<String> inMap = Stream.of("keep3");
        String mapJson = serializer.serializeValue(Map.of("data", inMap));
        assertThat(mapJson).contains("not captured");
        assertThat(inMap.toList()).containsExactly("keep3");
    }

    @Test
    void pluralAndShortSecretNamesRedacted() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("passwords", List.of("hunter2"));
        map.put("tokens", List.of("tok-secret"));
        map.put("apiKeys", List.of("sk-secret"));
        map.put("jwt", "jwt-secret");
        map.put("otp", "123456");
        map.put("cvv", "999");
        map.put("ssn", "111-22-3333");
        map.put("auth", "auth-secret");
        map.put("username", "ada");
        String json = serializer.serializeValue(map);
        assertThat(json).contains("ada")
                .doesNotContain("hunter2", "tok-secret", "sk-secret",
                        "jwt-secret", "123456", "999", "111-22-3333",
                        "auth-secret");
    }

    @Test
    void jwtAndHighEntropyValuesRedactedUnderAnyName() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0"
                + ".SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";
        assertThat(serializer.serializeValue(Map.of("note", jwt)))
                .doesNotContain(jwt).doesNotContain("eyJ");

        String random = "aB3dE6gH9jK2mN5pQ8sT1vW4xY7zA0cF";
        assertThat(serializer.serializeValue(Map.of("note", random)))
                .doesNotContain(random);

        String error = serializer.buildErrorMessage(
                new IllegalStateException("failed jwt=" + jwt + " otp=123456"));
        assertThat(error).doesNotContain(jwt).doesNotContain("123456");
    }
}
