package com.apiscope.core.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }

    @Test
    void socketAddressUsedAndForwardedForIgnoredWithoutTrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver(List.of());

        assertThat(resolver.resolve(request("203.0.113.10", "127.0.0.1")))
                .contains("203.0.113.10");
        assertThat(resolver.isLoopbackClient(request("203.0.113.10", "127.0.0.1")))
                .isFalse();
        // Behind an unlisted same-host proxy the socket address is loopback;
        // that documented case is allowed (list the proxy as trusted to use
        // the real client address instead).
        assertThat(resolver.isLoopbackClient(request("127.0.0.1", "203.0.113.10")))
                .isTrue();
    }

    @Test
    void trustedProxyChainResolvesFirstUntrustedHop() {
        ClientIpResolver resolver =
                new ClientIpResolver(List.of("10.0.0.1", "10.0.0.2"));

        assertThat(resolver.resolve(request("10.0.0.2", "203.0.113.10, 10.0.0.1")))
                .contains("203.0.113.10");
        assertThat(resolver.resolve(request("10.0.0.1", null))).contains("10.0.0.1");
        assertThat(resolver.resolve(request("10.0.0.1", "  "))).contains("10.0.0.1");
    }

    @Test
    void loopbackFormsAndFailClosedForms() {
        ClientIpResolver resolver = new ClientIpResolver(List.of());

        assertThat(resolver.isLoopbackClient(request("127.0.0.2", null))).isTrue();
        assertThat(resolver.isLoopbackClient(request("::1", null))).isTrue();
        assertThat(resolver.isLoopbackClient(request("192.168.1.20", null))).isFalse();
        assertThat(resolver.isLoopbackClient(request("localhost", null))).isFalse();
        assertThat(resolver.isLoopbackClient(request("", null))).isFalse();
        assertThat(resolver.resolve(request("", null))).isEmpty();
        assertThat(resolver.isLoopbackClient(null)).isFalse();
    }

    @Test
    void allTrustedChainFailsClosed() {
        ClientIpResolver resolver =
                new ClientIpResolver(List.of("127.0.0.1", "10.0.0.1"));

        // Every hop is a trusted proxy: the real client is absent, so the
        // leftmost proxy must not be mistaken for a loopback client.
        assertThat(resolver.resolve(request("10.0.0.1", "127.0.0.1"))).isEmpty();
        assertThat(resolver.isLoopbackClient(request("10.0.0.1", "127.0.0.1")))
                .isFalse();
    }

    @Test
    void addressFormsNormalisedForTrustedComparison() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("10.0.0.1", "::1"));

        assertThat(resolver.resolve(
                request("::ffff:10.0.0.1", "203.0.113.10"))).contains("203.0.113.10");
        assertThat(resolver.resolve(
                request("10.0.0.1", "203.0.113.10:1234"))).contains("203.0.113.10");
        assertThat(resolver.isLoopbackClient(request("::ffff:127.0.0.1", null)))
                .isTrue();
        assertThat(resolver.isLoopbackClient(
                request("0:0:0:0:0:0:0:1", null))).isTrue();
    }

}
