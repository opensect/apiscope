package com.apiscope.core.security;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.config.RequestBodyLimitFilter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CSRF/DNS-rebinding guard and request-body cap for APIScope POSTs.
 */
class CrossSiteAndBodyLimitTest {

    private static final String TOKEN = "admin-token-123";

    private MockHttpServletRequest post(String path) {
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", path);
        request.setScheme("http");
        request.setServerName("localhost");
        request.setServerPort(8080);
        request.setRemoteAddr("127.0.0.1");
        return request;
    }

    private boolean allowed(MockHttpServletRequest request,
                            ProtectionSettings settings) throws Exception {
        var interceptor = new ProtectedEndpointInterceptor(settings,
                new AuthenticatedUserDetector(() -> null));
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean result = interceptor.preHandle(request, response,
                new Object());
        if (!result) {
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString())
                    .contains("\"kind\":");
        }
        return result;
    }

    private ProtectionSettings settings(List<String> allowedOrigins) {
        return new ProtectionSettings(TOKEN, false, false, List.of(),
                null, allowedOrigins);
    }

    @Test
    void crossSiteBrowserPostBlockedEvenFromLoopback() throws Exception {
        var request = post(ProtectedEndpoints.REINDEX_PATH);
        request.addHeader("Origin", "https://evil.example");
        request.addHeader("Sec-Fetch-Site", "cross-site");
        assertThat(allowed(request, settings(List.of()))).isFalse();

        var chat = post("/apiscope/api/chat");
        chat.addHeader("Origin", "https://evil.example");
        assertThat(allowed(chat, settings(List.of()))).isFalse();
    }

    @Test
    void sameOriginUiAndHeaderlessClientsPass() throws Exception {
        var ui = post(ProtectedEndpoints.REINDEX_PATH);
        ui.addHeader("Origin", "http://localhost:8080");
        ui.addHeader("Sec-Fetch-Site", "same-origin");
        assertThat(allowed(ui, settings(List.of()))).isTrue();

        var curl = post(ProtectedEndpoints.REINDEX_PATH);
        assertThat(allowed(curl, settings(List.of()))).isTrue();
    }

    @Test
    void secFetchSiteAloneBlocksCrossSite() throws Exception {
        var request = post(ProtectedEndpoints.MOCK_DATA_PATH);
        request.addHeader("Sec-Fetch-Site", "same-site");
        assertThat(allowed(request, settings(List.of()))).isFalse();

        var none = post(ProtectedEndpoints.MOCK_DATA_PATH);
        none.addHeader("Sec-Fetch-Site", "none");
        assertThat(allowed(none, settings(List.of()))).isTrue();
    }

    @Test
    void corsAllowlistedDevUiAndAdminTokenPass() throws Exception {
        var devUi = post(ProtectedEndpoints.REINDEX_PATH);
        devUi.addHeader("Origin", "http://localhost:5173");
        assertThat(allowed(devUi,
                settings(List.of("http://localhost:5173")))).isTrue();
        assertThat(allowed(devUi, settings(List.of()))).isFalse();

        var tokenClient = post(ProtectedEndpoints.REINDEX_PATH);
        tokenClient.addHeader("Origin", "https://evil.example");
        tokenClient.addHeader(ProtectedEndpoints.ADMIN_TOKEN_HEADER,
                TOKEN);
        assertThat(allowed(tokenClient, settings(List.of()))).isTrue();
    }

    @Test
    void malformedOriginFailsClosed() throws Exception {
        for (String origin : List.of("null", "not a url",
                "http://localhost:8080/path",
                "http://user@localhost:8080")) {
            var request = post(ProtectedEndpoints.REINDEX_PATH);
            request.addHeader("Origin", origin);
            assertThat(allowed(request, settings(List.of())))
                    .as(origin).isFalse();
        }
    }

    @Test
    void bodyLimitRejectsOversizedAndReplaysSmallBodies()
            throws Exception {
        var properties = new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.AiService.defaults(),
                ApiScopeProperties.Tracing.defaults(), List.of(), null,
                ApiScopeProperties.Index.defaults(),
                new ApiScopeProperties.Security(false, 1),
                ApiScopeProperties.Graph.defaults(),
                ApiScopeProperties.Ui.defaults());
        var filter = new RequestBodyLimitFilter(properties);

        // Over the 1 KB cap via Content-Length.
        var big = post("/apiscope/api/chat");
        big.setContent("x".repeat(2048).getBytes(StandardCharsets.UTF_8));
        var bigResponse = new MockHttpServletResponse();
        AtomicReference<Boolean> chainRan = new AtomicReference<>(false);
        filter.doFilter(big, bigResponse, (req, res) -> chainRan.set(true));
        assertThat(chainRan).hasValue(false);
        assertThat(bigResponse.getStatus()).isEqualTo(413);
        assertThat(bigResponse.getContentAsString())
                .contains("\"kind\":\"payload-too-large\"");

        // Chunked-style: no content length, still capped while reading.
        var chunked = post("/apiscope/api/chat");
        chunked.setContent("x".repeat(2048).getBytes(StandardCharsets.UTF_8));
        chunked.removeHeader("Content-Length");
        var chunkedResponse = new MockHttpServletResponse();
        filter.doFilter(chunked, chunkedResponse,
                (req, res) -> chainRan.set(true));
        assertThat(chunkedResponse.getStatus()).isEqualTo(413);

        // Small body is replayed intact.
        var small = post("/apiscope/api/chat");
        small.setContent("{\"question\":\"hi\"}"
                .getBytes(StandardCharsets.UTF_8));
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain chain = (req, res) -> seen.set(new String(
                req.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8));
        filter.doFilter(small, new MockHttpServletResponse(), chain);
        assertThat(seen).hasValue("{\"question\":\"hi\"}");

        // Host-app paths are untouched even when huge.
        var host = post("/api/orders");
        host.setContent("x".repeat(100_000).getBytes(StandardCharsets.UTF_8));
        AtomicReference<Integer> hostBytes = new AtomicReference<>();
        filter.doFilter(host, new MockHttpServletResponse(),
                (req, res) -> hostBytes.set(
                        req.getInputStream().readAllBytes().length));
        assertThat(hostBytes).hasValue(100_000);
    }
}
