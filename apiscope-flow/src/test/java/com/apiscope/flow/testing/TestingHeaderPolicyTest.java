package com.apiscope.flow.testing;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestingHeaderPolicyTest {

    @Test
    void forwardsOnlyAllowlistedRequestHeaders() {
        // Map.ofEntries: more than Map.of's 10-entry limit.
        Map<String, String> filtered = TestingHeaderPolicy.filterRequestHeaders(Map.ofEntries(
                Map.entry("Authorization", "Bearer test"),
                Map.entry("Content-Type", "application/json"),
                Map.entry("Accept", "application/json"),
                Map.entry("X-Custom", "yes"),
                Map.entry("Host", "169.254.169.254"),
                Map.entry("Content-Length", "999"),
                Map.entry("Connection", "keep-alive"),
                Map.entry("Cookie", "session=abc"),
                Map.entry("X-Forwarded-For", "1.2.3.4"),
                Map.entry("X-ApiScope-Admin-Token", "secret"),
                Map.entry("X-Flow-Trace-Id", "spoof"),
                Map.entry("User-Agent", "test")));

        assertThat(filtered).containsOnlyKeys(
                "Authorization", "Content-Type", "Accept", "X-Custom");
    }

    @Test
    void malformedHeaderNameOrValueRejected() {
        assertThatThrownBy(() -> TestingHeaderPolicy.filterRequestHeaders(
                Map.of("Bad Header", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestingHeaderPolicy.filterRequestHeaders(
                Map.of("X-Test", "ok\r\nInjected: yes")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void smugglingHeadersBlockedAndCaseVariantsDeduped() {
        Map<String, String> headers = new java.util.LinkedHashMap<>();
        headers.put("X-Api-Key", "first");
        headers.put("x-api-key", "second");
        headers.put("X-Original-URL", "/admin");
        headers.put("X-Rewrite-URL", "/admin");
        headers.put("X-HTTP-Method-Override", "DELETE");
        headers.put("X-Client-IP", "127.0.0.1");
        Map<String, String> filtered =
                TestingHeaderPolicy.filterRequestHeaders(headers);
        assertThat(filtered).hasSize(1)
                .containsEntry("x-api-key", "second");
    }

    @Test
    void oversizedAndControlCharHeadersRejected() {
        assertThatThrownBy(() -> TestingHeaderPolicy.filterRequestHeaders(
                Map.of("X-Test", "v".repeat(9000))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
        assertThatThrownBy(() -> TestingHeaderPolicy.filterRequestHeaders(
                Map.of("X-Test", "ok\u0001bad")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TestingHeaderPolicy.filterRequestHeaders(
                Map.of("X-" + "a".repeat(200), "v")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void responseHeadersReducedToSafeSubset() {
        HttpHeaders headers = new HttpHeaders();
        headers.put("Content-Type", List.of("application/json"));
        headers.put("Set-Cookie", List.of("session=abc"));
        headers.put("Location", List.of("/api/users/1"));
        headers.put("X-RateLimit-Remaining", List.of("9"));
        headers.put("X-Internal-Debug", List.of("nope"));

        Map<String, String> filtered = TestingHeaderPolicy.filterResponseHeaders(headers);

        assertThat(filtered).containsOnlyKeys(
                "content-type", "location", "x-ratelimit-remaining");
    }
}
