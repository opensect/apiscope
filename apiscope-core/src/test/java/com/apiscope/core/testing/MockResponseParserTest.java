package com.apiscope.core.testing;

import com.apiscope.core.testing.MockDataResponse.Values;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MockResponseParserTest {

    private final MockResponseParser parser = new MockResponseParser();

    @Test
    void parsesValidJsonAndCoercesTypes() {
        Optional<Values> values = parser.parse("""
                {"pathParams":{"id":42},"queryParams":{"notify":true},
                 "headers":{"Content-Type":"application/json"},
                 "body":{"name":"Ada Test","email":"ada@example.com","age":"36",
                         "address":{"city":"Test City","zipCode":"10001"},
                         "tags":["a","b"]}}
                """, MockDataTestSupport.createUserEndpoint());

        assertThat(values).isPresent();
        assertThat(values.get().pathParams()).containsEntry("id", "42");
        assertThat(values.get().queryParams()).containsEntry("notify", "true");
        assertThat(values.get().body())
                .containsEntry("name", "Ada Test")
                .containsEntry("age", 36L);
        assertThat(values.get().body().get("address"))
                .isEqualTo(Map.of("city", "Test City", "zipCode", "10001"));
        assertThat(values.get().body().get("tags")).isEqualTo(java.util.List.of("a", "b"));
    }

    @Test
    void toleratesCodeFencesAndValuesWrapper() {
        Optional<Values> values = parser.parse("""
                Here you go:
                ```json
                {"values":{"pathParams":{"id":"7"},"queryParams":{},"headers":{},"body":null}}
                ```
                """, MockDataTestSupport.getUserEndpoint());

        assertThat(values).isPresent();
        assertThat(values.get().pathParams()).containsEntry("id", "7");
        assertThat(values.get().body()).isNull();
    }

    @Test
    void garbageOutputYieldsEmpty() {
        assertThat(parser.parse("I cannot help with that.",
                MockDataTestSupport.getUserEndpoint())).isEmpty();
        assertThat(parser.parse("{not json", MockDataTestSupport.getUserEndpoint())).isEmpty();
        assertThat(parser.parse("", MockDataTestSupport.getUserEndpoint())).isEmpty();
        assertThat(parser.parse(null, MockDataTestSupport.getUserEndpoint())).isEmpty();
    }

    @Test
    void dropsUnknownFieldsAndWrongTypes() {
        Optional<Values> values = parser.parse("""
                {"pathParams":{"id":"1","evil":"x"},
                 "queryParams":{"unknown":"y"},
                 "headers":{"Host":"169.254.169.254","Cookie":"session=abc","X-Test":"ok"},
                 "body":{"name":"Test","age":"not-a-number","isAdmin":true,
                         "address":"not-an-object"}}
                """, MockDataTestSupport.createUserEndpoint());

        assertThat(values).isPresent();
        assertThat(values.get().pathParams()).containsOnlyKeys("id");
        assertThat(values.get().queryParams()).isEmpty();
        assertThat(values.get().headers()).containsOnlyKeys("X-Test");
        assertThat(values.get().body()).containsOnlyKeys("name", "password");
    }

    @Test
    void secretFieldsAlwaysBecomePlaceholders() {
        Optional<Values> values = parser.parse("""
                {"pathParams":{"id":"1"},"queryParams":{},"headers":{"Authorization":"Bearer real-looking"},
                 "body":{"password":"hunter2-real","name":"Test"}}
                """, MockDataTestSupport.createUserEndpoint());

        assertThat(values).isPresent();
        assertThat(values.get().body()).containsEntry("password", "test-password-123");
        assertThat(values.get().headers())
                .containsEntry("Authorization", "Bearer test-token-123");
    }

    @Test
    void bodyDroppedWhenEndpointTakesNoBody() {
        Optional<Values> values = parser.parse(
                "{\"pathParams\":{\"id\":\"1\"},\"body\":{\"x\":1}}",
                MockDataTestSupport.getUserEndpoint());

        assertThat(values).isPresent();
        assertThat(values.get().body()).isNull();
    }
}
