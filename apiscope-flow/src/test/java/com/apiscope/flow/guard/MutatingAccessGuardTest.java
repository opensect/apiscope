package com.apiscope.flow.guard;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flow-side execute guard matrix (defence-in-depth when the core
 * interceptor is absent): loopback / token / authenticated / anonymous /
 * remote, opt-out, trusted-proxy resolution, fail-closed addresses.
 */
class MutatingAccessGuardTest {

    private static final String TOKEN = "s3cret-admin-token";
    private static final String REMOTE = "203.0.113.10";

    private MutatingAccessGuard guard(boolean allowRemote, String token,
                                      List<String> trustedProxies,
                                      Object authentication) {
        return new MutatingAccessGuard("API testing",
                new FlowGuardSettings(allowRemote, token, trustedProxies),
                new FlowAuthenticatedUserDetector(() -> authentication));
    }

    private MockHttpServletRequest caller(String remoteAddr, String forwardedFor,
                                          String tokenHeader) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        if (tokenHeader != null) {
            request.addHeader(MutatingAccessGuard.ADMIN_TOKEN_HEADER, tokenHeader);
        }
        return request;
    }

    private MockHttpServletRequest caller(String remoteAddr) {
        return caller(remoteAddr, null, null);
    }

    @Test
    void loopbackAllowedRemoteDeniedWithFix() {
        MutatingAccessGuard guard = guard(false, null, List.of(), null);

        assertThat(guard.isCallerAllowed(caller("127.0.0.1"))).isTrue();
        assertThat(guard.isCallerAllowed(caller("::1"))).isTrue();
        assertThat(guard.isCallerAllowed(caller(REMOTE))).isFalse();
        assertThat(guard.rejectionMessage())
                .contains("localhost")
                .contains(MutatingAccessGuard.ADMIN_TOKEN_HEADER)
                .contains("log in")
                .contains("apiscope.flow.allow-remote-access=true")
                .doesNotContain("allow-remote-admin");
    }

    @Test
    void validTokenAllowsRemoteInvalidOrUnconfiguredDoesNot() {
        MutatingAccessGuard guard = guard(false, TOKEN, List.of(), null);
        assertThat(guard.isCallerAllowed(caller(REMOTE, null, TOKEN))).isTrue();
        assertThat(guard.isCallerAllowed(caller(REMOTE, null, "wrong"))).isFalse();
        assertThat(guard.isCallerAllowed(caller(REMOTE))).isFalse();

        MutatingAccessGuard noToken = guard(false, null, List.of(), null);
        assertThat(noToken.isCallerAllowed(caller(REMOTE, null, "anything"))).isFalse();
    }

    @Test
    void authenticatedAllowedAnonymousAndUnauthenticatedDenied() {
        assertThat(guard(false, null, List.of(),
                FakeFlowAuthentications.loggedInUser())
                .isCallerAllowed(caller(REMOTE))).isTrue();
        assertThat(guard(false, null, List.of(),
                FakeFlowAuthentications.anonymousPrincipal())
                .isCallerAllowed(caller(REMOTE))).isFalse();
        assertThat(guard(false, null, List.of(),
                FakeFlowAuthentications.unauthenticated())
                .isCallerAllowed(caller(REMOTE))).isFalse();
        var anonymousToken = new FlowAuthenticatedUserDetector(
                FakeFlowAuthentications.FakeAnonymousToken::new,
                FakeFlowAuthentications.FakeAnonymousToken.class.getName());
        var guard = new MutatingAccessGuard("Flow tracer",
                FlowGuardSettings.defaults(), anonymousToken);
        assertThat(guard.isCallerAllowed(caller(REMOTE))).isFalse();
    }

    @Test
    void springSecurityAbsentReportsNoAuthenticatedUser() {
        assertThat(FlowAuthenticatedUserDetector.springSecurity()
                .isAuthenticatedUser()).isFalse();
    }

    @Test
    void remoteAccessOptOutAllowsRemote() {
        assertThat(guard(true, null, List.of(), null)
                .isCallerAllowed(caller(REMOTE))).isTrue();
    }

    @Test
    void spoofedForwardedForIgnoredTrustedChainHonoured() {
        MutatingAccessGuard untrusted = guard(false, null, List.of(), null);
        assertThat(untrusted.isCallerAllowed(caller(REMOTE, "127.0.0.1", null)))
                .isFalse();

        MutatingAccessGuard trusted =
                guard(false, null, List.of("10.0.0.1", "10.0.0.2"), null);
        assertThat(trusted.isCallerAllowed(caller("10.0.0.1", REMOTE, null)))
                .isFalse();
        assertThat(trusted.isCallerAllowed(caller("10.0.0.1", "127.0.0.1", null)))
                .isTrue();
        assertThat(trusted.isCallerAllowed(
                caller("10.0.0.2", REMOTE + ", 10.0.0.1", null))).isFalse();
        assertThat(trusted.isCallerAllowed(
                caller("10.0.0.2", "127.0.0.1, 10.0.0.1", null))).isTrue();
    }

    @Test
    void unverifiableAddressFailsClosed() {
        MutatingAccessGuard guard = guard(false, null, List.of(), null);
        assertThat(guard.isCallerAllowed(null)).isFalse();
        for (String remote : List.of("", "999.999.999.999", "localhost",
                "0177.0.0.1")) {
            assertThat(guard.isCallerAllowed(caller(remote))).as(remote).isFalse();
        }
    }
}
