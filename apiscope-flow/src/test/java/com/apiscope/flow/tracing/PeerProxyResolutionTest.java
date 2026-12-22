package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Span-collection peer proxy resolution mirrors the core module. */
class PeerProxyResolutionTest {

    @Test
    void configuredProxyAndNoProxyBypass() {
        Proxy resolved = PeerCollector.resolvePeerProxy(
                "http://billing:8080", "http://corp-proxy:3128",
                List.of(), Map.of());
        assertThat(resolved.type()).isEqualTo(Proxy.Type.HTTP);
        assertThat(((InetSocketAddress) resolved.address())
                .getHostString()).isEqualTo("corp-proxy");

        assertThat(PeerCollector.resolvePeerProxy(
                "https://billing.example.com",
                "http://corp-proxy:3128",
                List.of(".example.com"), Map.of()))
                .isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void environmentProxyAndDirectDefault() {
        assertThat(PeerCollector.resolvePeerProxy(
                "http://billing:8080", null, List.of(),
                Map.of("HTTP_PROXY", "http://env-proxy:8080")).type())
                .isEqualTo(Proxy.Type.HTTP);
        assertThat(PeerCollector.resolvePeerProxy(
                "http://billing:8080", null, List.of(), Map.of()))
                .isEqualTo(Proxy.NO_PROXY);
        // Credentials in a proxy URL are never used.
        assertThat(PeerCollector.resolvePeerProxy(
                "http://billing:8080", "http://user:p4ss@proxy:3128",
                List.of(), Map.of())).isEqualTo(Proxy.NO_PROXY);
    }
}
