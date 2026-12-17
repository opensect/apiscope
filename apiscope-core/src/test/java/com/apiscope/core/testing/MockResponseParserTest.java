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
        // X-Test is not a declared header parameter: dropped.
        assertThat(values.get().headers()).isEmpty();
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

    @Test
    void headersAllowlistedToDeclaredPlusContentTypeAndAuthorization() {
        var endpoint = new com.apiscope.core.scanner.ApiEndpointMetadata(
                "/api/users/{id}", "POST", "UserController", "com.example.user",
                "createUser", "Create a user",
                java.util.List.of("id"), java.util.List.of(), java.util.List.of(),
                null, java.util.List.of(), "UserResponse", false, false, null,
                java.util.List.of(), java.util.List.of(),
                java.util.List.of(new com.apiscope.core.scanner.ApiEndpointMetadata
                        .ParamInfo("X-Tenant", true)),
                java.util.List.of(), java.util.List.of());
        Optional<Values> values = parser.parse("""
                {"pathParams":{"id":"1"},"queryParams":{},
                 "headers":{"X-Tenant":"acme","Content-Type":"application/json",
                            "X-ApiScope-Peer-Token":"leak","Forwarded":"for=1.2.3.4",
                            "X-Real-IP":"1.2.3.4","X-Original-URL":"/admin",
                            "X-Custom":"nope"},
                 "body":null}
                """, endpoint);

        assertThat(values).isPresent();
        assertThat(values.get().headers())
                .containsOnlyKeys("X-Tenant", "Content-Type");
    }

    @Test
    void numericSecretLookingFieldsKeepNumericValues() {
        var endpoint = new com.apiscope.core.scanner.ApiEndpointMetadata(
                "/api/tokens", "POST", "TokenController", "com.example",
                "create", "Create", java.util.List.of(), java.util.List.of(),
                java.util.List.of(), "TokenRequest",
                java.util.List.of(
                        new com.apiscope.core.scanner.ApiEndpointMetadata
                                .RequestBodyField("tokenCount", "int"),
                        new com.apiscope.core.scanner.ApiEndpointMetadata
                                .RequestBodyField("passwordLength", "int"),
                        new com.apiscope.core.scanner.ApiEndpointMetadata
                                .RequestBodyField("accessToken", "String")),
                "TokenResponse");
        Optional<Values> values = parser.parse("""
                {"pathParams":{},"queryParams":{},"headers":{},
                 "body":{"tokenCount":5,"passwordLength":12,
                         "accessToken":"real-looking"}}
                """, endpoint);

        assertThat(values).isPresent();
        assertThat(values.get().body())
                .containsEntry("tokenCount", 5L)
                .containsEntry("passwordLength", 12L)
                .containsEntry("accessToken", "test-token-123");
    }

    @Test
    void nonFiniteDecimalsAndFractionalIntegersRejected() {
        var endpoint = new com.apiscope.core.scanner.ApiEndpointMetadata(
                "/api/measure", "POST", "MeasureController", "com.example",
                "create", "Create", java.util.List.of(), java.util.List.of(),
                java.util.List.of(), "MeasureRequest",
                java.util.List.of(
                        new com.apiscope.core.scanner.ApiEndpointMetadata
                                .RequestBodyField("ratio", "double"),
                        new com.apiscope.core.scanner.ApiEndpointMetadata
                                .RequestBodyField("count", "int")),
                "MeasureResponse");

        var nan = parser.parse("""
                {"body":{"ratio":"NaN","count":1.9}}
                """, endpoint);
        assertThat(nan).isPresent();
        assertThat(nan.get().body()).isEmpty();

        var infinity = parser.parse("""
                {"body":{"ratio":"Infinity","count":2.0}}
                """, endpoint);
        assertThat(infinity).isPresent();
        assertThat(infinity.get().body()).containsOnlyKeys("count")
                .containsEntry("count", 2L);
    }

}
