package com.apiscope.flow.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loopback guard address variants: IPv4/IPv6 loopback forms pass, LAN and
 * public addresses fail, X-Forwarded-For is never trusted, and anything
 * unverifiable fails closed.
 */
class LoopbackAccessGuardTest {

    private final LoopbackAccessGuard guard =
            new LoopbackAccessGuard(false, "Flow Tracer");

    private boolean allowed(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        return guard.isCallerAllowed(request);
    }

    @Test
    @DisplayName("IPv4 and IPv6 loopback forms are allowed")
    void loopbackForms_allowed() {
        assertThat(allowed("127.0.0.1", null)).isTrue();
        assertThat(allowed("127.0.0.2", null)).isTrue();
        assertThat(allowed("::1", null)).isTrue();
        assertThat(allowed("0:0:0:0:0:0:0:1", null)).isTrue();
    }

    @Test
    @DisplayName("LAN, public, and metadata addresses are rejected")
    void nonLoopback_rejected() {
        assertThat(allowed("192.168.1.20", null)).isFalse();
        assertThat(allowed("10.0.0.5", null)).isFalse();
        assertThat(allowed("203.0.113.7", null)).isFalse();
        assertThat(allowed("169.254.169.254", null)).isFalse();
        assertThat(allowed("fd00:ec2::254", null)).isFalse();
    }

    @Test
    @DisplayName("X-Forwarded-For claiming loopback does not help a remote caller")
    void forwardedFor_neverTrusted() {
        assertThat(allowed("203.0.113.7", "127.0.0.1")).isFalse();
        assertThat(allowed("127.0.0.1", "203.0.113.7")).isTrue();
    }

    @Test
    @DisplayName("missing, blank, or unparseable remote address fails closed")
    void unverifiable_failsClosed() {
        assertThat(guard.isCallerAllowed(null)).isFalse();
        assertThat(allowed("", null)).isFalse();
        assertThat(allowed("   ", null)).isFalse();
        assertThat(allowed("999.999.999.999", null)).isFalse();
    }

    @Test
    @DisplayName("remote-access opt-in allows any caller; rejection names the property")
    void optIn_allowsRemote() {
        LoopbackAccessGuard open = new LoopbackAccessGuard(true, "API Testing");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.7");

        assertThat(open.isCallerAllowed(request)).isTrue();
        assertThat(guard.rejectionMessage())
                .contains("apiscope.flow.allow-remote-access=true");
    }
}
