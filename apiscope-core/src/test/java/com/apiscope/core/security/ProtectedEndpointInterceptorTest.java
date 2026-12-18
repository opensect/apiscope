package com.apiscope.core.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guard matrix for the central protection interceptor: every protected
 * endpoint against loopback / valid+invalid token / authenticated /
 * anonymous / plain remote callers, plus opt-out scoping and trusted-proxy
 * client-IP resolution. No network: mock servlet requests only.
 */
class ProtectedEndpointInterceptorTest {

    private static final String TOKEN = "s3cret-admin-token";
    private static final String REMOTE = "203.0.113.10";
    private static final List<String> ALL_PATHS = List.of(
            ProtectedEndpoints.REINDEX_PATH,
            ProtectedEndpoints.MOCK_DATA_PATH,
            ProtectedEndpoints.TESTING_EXECUTE_PATH,
            ProtectedEndpoints.FLOW_EXECUTE_PATH,
            ProtectedEndpoints.LLM_CONFIG_CHAT_PATH,
            ProtectedEndpoints.LLM_CONFIG_EMBEDDING_PATH,
            ProtectedEndpoints.LLM_CONFIG_CHAT_CLEAR_PATH,
            ProtectedEndpoints.LLM_CONFIG_EMBEDDING_CLEAR_PATH,
            ProtectedEndpoints.LLM_MODELS_PATH,
            ProtectedEndpoints.LLM_USAGE_RESET_PATH);
    private static final Map<String, String> OPT_OUT_BY_PATH = Map.of(
            ProtectedEndpoints.REINDEX_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.MOCK_DATA_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.TESTING_EXECUTE_PATH, "apiscope.flow.allow-remote-access",
            ProtectedEndpoints.FLOW_EXECUTE_PATH, "apiscope.flow.allow-remote-access",
            ProtectedEndpoints.LLM_CONFIG_CHAT_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.LLM_CONFIG_EMBEDDING_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.LLM_CONFIG_CHAT_CLEAR_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.LLM_CONFIG_EMBEDDING_CLEAR_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.LLM_MODELS_PATH, "apiscope.security.allow-remote-admin",
            ProtectedEndpoints.LLM_USAGE_RESET_PATH, "apiscope.security.allow-remote-admin");

    private record Result(boolean allowed, int status, String body) {
    }

    private Result call(ProtectionSettings settings, Object authentication,
                        String method, String path, String remoteAddr,
                        String forwardedFor, String tokenHeader) throws Exception {
        var interceptor = new ProtectedEndpointInterceptor(settings,
                new AuthenticatedUserDetector(() -> authentication));
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        if (tokenHeader != null) {
            request.addHeader(ProtectedEndpoints.ADMIN_TOKEN_HEADER, tokenHeader);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request, response, new Object());
        return new Result(allowed, response.getStatus(), response.getContentAsString());
    }

    private Result post(ProtectionSettings settings, Object authentication,
                        String path, String remoteAddr, String tokenHeader)
            throws Exception {
        return call(settings, authentication, "POST", path, remoteAddr, null, tokenHeader);
    }

    private ProtectionSettings settings(String token, boolean allowAdmin,
                                        boolean allowAccess) {
        return new ProtectionSettings(token, allowAdmin, allowAccess, List.of());
    }

    @Test
    void loopbackCallerAllowedOnEveryProtectedEndpoint() throws Exception {
        for (String path : ALL_PATHS) {
            Result result = post(settings(null, false, false), null,
                    path, "127.0.0.1", null);
            assertThat(result.allowed()).as(path).isTrue();
        }
    }

    @Test
    void remoteCallerDenied403WithFixOnEveryProtectedEndpoint() throws Exception {
        for (String path : ALL_PATHS) {
            Result result = post(settings(null, false, false), null,
                    path, REMOTE, null);
            assertThat(result.allowed()).as(path).isFalse();
            assertThat(result.status()).as(path).isEqualTo(403);
            assertThat(result.body()).as(path)
                    .contains("\"error\"")
                    .contains("localhost")
                    .contains(ProtectedEndpoints.ADMIN_TOKEN_HEADER)
                    .contains("log in")
                    .contains(OPT_OUT_BY_PATH.get(path) + "=true");
        }
    }

    @Test
    void validAdminTokenAllowsRemoteInvalidDoesNot() throws Exception {
        for (String path : ALL_PATHS) {
            assertThat(post(settings(TOKEN, false, false), null, path, REMOTE, TOKEN)
                    .allowed()).as(path).isTrue();
            Result invalid = post(settings(TOKEN, false, false), null,
                    path, REMOTE, "wrong-token");
            assertThat(invalid.allowed()).as(path).isFalse();
            assertThat(invalid.status()).as(path).isEqualTo(403);
            // Neither the configured nor the provided token is echoed back.
            assertThat(invalid.body()).as(path)
                    .doesNotContain(TOKEN).doesNotContain("wrong-token");
            assertThat(post(settings(TOKEN, false, false), null, path, REMOTE, null)
                    .allowed()).as(path).isFalse();
        }
    }

    @Test
    void tokenHeaderDoesNotCountWhenNoTokenConfigured() throws Exception {
        for (String path : ALL_PATHS) {
            assertThat(post(settings(null, false, false), null, path, REMOTE, "anything")
                    .allowed()).as(path).isFalse();
            assertThat(post(settings("  ", false, false), null, path, REMOTE, "")
                    .allowed()).as(path).isFalse();
        }
    }

    @Test
    void authenticatedUserAllowedAnonymousDenied() throws Exception {
        for (String path : ALL_PATHS) {
            assertThat(post(settings(null, false, false),
                    FakeAuthentications.loggedInUser(), path, REMOTE, null)
                    .allowed()).as(path).isTrue();
            assertThat(post(settings(null, false, false),
                    FakeAuthentications.anonymousPrincipal(), path, REMOTE, null)
                    .allowed()).as(path).isFalse();
            assertThat(post(settings(null, false, false),
                    FakeAuthentications.unauthenticated(), path, REMOTE, null)
                    .allowed()).as(path).isFalse();
        }
    }

    @Test
    void adminOptOutDoesNotUnprotectExecuteEndpoints() throws Exception {
        ProtectionSettings settings = settings(null, true, false);
        assertThat(post(settings, null, ProtectedEndpoints.REINDEX_PATH, REMOTE, null)
                .allowed()).isTrue();
        assertThat(post(settings, null, ProtectedEndpoints.MOCK_DATA_PATH, REMOTE, null)
                .allowed()).isTrue();
        assertThat(post(settings, null, ProtectedEndpoints.TESTING_EXECUTE_PATH, REMOTE, null)
                .allowed()).isFalse();
        assertThat(post(settings, null, ProtectedEndpoints.FLOW_EXECUTE_PATH, REMOTE, null)
                .allowed()).isFalse();
    }

    @Test
    void flowOptOutDoesNotUnprotectAdminEndpoints() throws Exception {
        ProtectionSettings settings = settings(null, false, true);
        assertThat(post(settings, null, ProtectedEndpoints.TESTING_EXECUTE_PATH, REMOTE, null)
                .allowed()).isTrue();
        assertThat(post(settings, null, ProtectedEndpoints.FLOW_EXECUTE_PATH, REMOTE, null)
                .allowed()).isTrue();
        assertThat(post(settings, null, ProtectedEndpoints.REINDEX_PATH, REMOTE, null)
                .allowed()).isFalse();
        assertThat(post(settings, null, ProtectedEndpoints.MOCK_DATA_PATH, REMOTE, null)
                .allowed()).isFalse();
    }

    @Test
    void readOnlyAndUnprotectedPathsAreNotIntercepted() throws Exception {
        ProtectionSettings settings = settings(null, false, false);
        for (String path : List.of("/apiscope/api/status", "/apiscope/api/endpoints",
                "/apiscope/api/endpoint-metrics", "/apiscope/api/llm/models",
                "/apiscope/api/flow/traces/abc", "/apiscope/api/flow/spans/abc")) {
            assertThat(call(settings, null, "GET", path, REMOTE, null, null)
                    .allowed()).as(path).isTrue();
        }
        assertThat(post(settings, null, "/apiscope/api/chat", REMOTE, null)
                .allowed()).isTrue();
        // Only POST mutates; other methods on protected paths fall through
        // to the controller's 405 handling.
        assertThat(call(settings, null, "GET", ProtectedEndpoints.REINDEX_PATH,
                REMOTE, null, null).allowed()).isTrue();
    }

    @Test
    void spoofedForwardedForIgnoredTrustedChainHonoured() throws Exception {
        String path = ProtectedEndpoints.REINDEX_PATH;
        // Untrusted peer claiming loopback via X-Forwarded-For: still remote.
        assertThat(call(settings(null, false, false), null, "POST", path,
                REMOTE, "127.0.0.1", null).allowed()).isFalse();

        ProtectionSettings trusted = new ProtectionSettings(
                null, false, false, List.of("10.0.0.1", "10.0.0.2"));
        // Trusted proxy reporting a remote client: denied.
        assertThat(call(trusted, null, "POST", path,
                "10.0.0.1", REMOTE, null).allowed()).isFalse();
        // Trusted proxy reporting a loopback client: allowed.
        assertThat(call(trusted, null, "POST", path,
                "10.0.0.1", "127.0.0.1", null).allowed()).isTrue();
        // Chain of trusted proxies: first untrusted hop is the client.
        assertThat(call(trusted, null, "POST", path,
                "10.0.0.2", REMOTE + ", 10.0.0.1", null).allowed()).isFalse();
        assertThat(call(trusted, null, "POST", path,
                "10.0.0.2", "127.0.0.1, 10.0.0.1", null).allowed()).isTrue();
    }

    @Test
    void unverifiableCallerAddressFailsClosed() throws Exception {
        String path = ProtectedEndpoints.FLOW_EXECUTE_PATH;
        for (String remote : List.of("", "999.999.999.999", "localhost",
                "0177.0.0.1", "not-an-ip")) {
            assertThat(post(settings(null, false, false), null, path, remote, null)
                    .allowed()).as(remote).isFalse();
        }
        assertThat(post(settings(null, false, false), null, path, "::1", null)
                .allowed()).isTrue();
    }

    @Test
    void contextPathAndTrailingSlashStillProtected() throws Exception {
        var interceptor = new ProtectedEndpointInterceptor(
                settings(null, false, false),
                new AuthenticatedUserDetector(() -> null));
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/myapp" + ProtectedEndpoints.REINDEX_PATH + "/");
        request.setContextPath("/myapp");
        request.setRemoteAddr(REMOTE);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void adminTokenCheckerNeverMatchesWhenUnconfigured() {
        assertThat(new AdminTokenChecker(null).matches("anything")).isFalse();
        assertThat(new AdminTokenChecker("  ").matches("")).isFalse();
        assertThat(new AdminTokenChecker(TOKEN).matches(null)).isFalse();
        assertThat(new AdminTokenChecker(TOKEN).matches(TOKEN)).isTrue();
        assertThat(new AdminTokenChecker(TOKEN).isConfigured()).isTrue();
        assertThat(new AdminTokenChecker(null).isConfigured()).isFalse();
    }

    @Test
    void encodedAndSemicolonVariantsCannotBypassProtection() throws Exception {
        // Spring routes the decoded lookup path, so these all reach the
        // reindex controller; the interceptor must see through them.
        for (String variant : List.of(
                "/apiscope/api/admin/%72eindex",
                "/apiscope/api/admin/reindex;foo",
                "/apiscope/api/admin/reindex;foo=bar/",
                "/apiscope/api//admin/reindex")) {
            Result remote = post(settings(null, false, false), null,
                    variant, REMOTE, null);
            assertThat(remote.allowed()).as(variant).isFalse();
            assertThat(remote.status()).as(variant).isEqualTo(403);
            Result loopback = post(settings(null, false, false), null,
                    variant, "127.0.0.1", null);
            assertThat(loopback.allowed()).as(variant).isTrue();
        }
    }

    @Test
    void peerTokenVerifiedOnEndpointsWhenConfigured() throws Exception {
        ProtectionSettings withPeerToken = new ProtectionSettings(
                "admin-token", false, false, List.of(), "peer-token");
        String path = ProtectedEndpoints.ENDPOINTS_PATH;

        // Remote without any token: refused.
        Result denied = call(withPeerToken, null, "GET", path, REMOTE, null, null);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body()).contains("X-ApiScope-Peer-Token");

        // Loopback (local UI) unaffected.
        assertThat(call(withPeerToken, null, "GET", path, "127.0.0.1", null, null)
                .allowed()).isTrue();
        // Admin token also passes.
        assertThat(call(withPeerToken, null, "GET", path, REMOTE, null, "admin-token")
                .allowed()).isTrue();

        // Valid peer token passes; wrong one does not.
        var interceptor = new ProtectedEndpointInterceptor(withPeerToken,
                new AuthenticatedUserDetector(() -> null));
        MockHttpServletRequest peerRequest =
                new MockHttpServletRequest("GET", path);
        peerRequest.setRemoteAddr(REMOTE);
        peerRequest.addHeader("X-ApiScope-Peer-Token", "peer-token");
        assertThat(interceptor.preHandle(peerRequest,
                new MockHttpServletResponse(), new Object())).isTrue();
        MockHttpServletRequest badPeerRequest =
                new MockHttpServletRequest("GET", path);
        badPeerRequest.setRemoteAddr(REMOTE);
        badPeerRequest.addHeader("X-ApiScope-Peer-Token", "wrong");
        assertThat(interceptor.preHandle(badPeerRequest,
                new MockHttpServletResponse(), new Object())).isFalse();

        // No peer token configured: existing behaviour, remote allowed.
        assertThat(call(settings(null, false, false), null, "GET", path,
                REMOTE, null, null).allowed()).isTrue();
    }

}
