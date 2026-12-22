package com.apiscope.core.peers;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Peer proxy resolution on restricted networks: configured property
 * first, then HTTP(S)_PROXY environment, NO_PROXY bypass, direct
 * otherwise — never a JVM-wide proxy.
 */
class PeerProxyTest {

    private static final URI PEER = URI.create("http://billing:8080");
    private static final URI SECURE_PEER =
            URI.create("https://billing.example.com");

    @Test
    void directWhenNothingConfigured() {
        var proxy = new PeerProxy(null, List.of(), Map.of());
        assertThat(proxy.forUri(PEER)).isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void configuredPropertyWinsOverEnvironment() {
        var proxy = new PeerProxy("http://corp-proxy:3128", List.of(),
                Map.of("HTTP_PROXY", "http://env-proxy:8080"));
        Proxy resolved = proxy.forUri(PEER);
        assertThat(resolved.type()).isEqualTo(Proxy.Type.HTTP);
        assertThat(((InetSocketAddress) resolved.address()).getHostString())
                .isEqualTo("corp-proxy");
        assertThat(((InetSocketAddress) resolved.address()).getPort())
                .isEqualTo(3128);
    }

    @Test
    void environmentProxyChosenByScheme() {
        var proxy = new PeerProxy(null, List.of(), Map.of(
                "HTTP_PROXY", "http://http-proxy:8080",
                "https_proxy", "http://https-proxy:8443"));
        assertThat(((InetSocketAddress) proxy.forUri(PEER).address())
                .getHostString()).isEqualTo("http-proxy");
        assertThat(((InetSocketAddress) proxy.forUri(SECURE_PEER)
                .address()).getHostString()).isEqualTo("https-proxy");
    }

    @Test
    void noProxyBypassesByHostSuffixAndPort() {
        var proxy = new PeerProxy("http://corp-proxy:3128",
                List.of(".example.com"), Map.of());
        assertThat(proxy.forUri(SECURE_PEER)).isEqualTo(Proxy.NO_PROXY);
        assertThat(proxy.forUri(PEER)).isNotEqualTo(Proxy.NO_PROXY);

        var envBypass = new PeerProxy("http://corp-proxy:3128",
                List.of(), Map.of("NO_PROXY", "billing:8080,other"));
        assertThat(envBypass.forUri(PEER)).isEqualTo(Proxy.NO_PROXY);
        assertThat(envBypass.forUri(
                URI.create("http://billing:9090")))
                .isNotEqualTo(Proxy.NO_PROXY);

        var star = new PeerProxy("http://corp-proxy:3128",
                List.of("*"), Map.of());
        assertThat(star.forUri(PEER)).isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void proxyUrlWithCredentialsIsRejected() {
        var proxy = new PeerProxy("http://user:p4ss@corp-proxy:3128",
                List.of(), Map.of());
        assertThat(proxy.forUri(PEER)).isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void unreachablePeerErrorNamesHostAndRemedy() {
        var blocked = HttpPeerTransport.failure(
                URI.create("http://billing:8080/apiscope"),
                new java.net.ConnectException("refused"), false);
        assertThat(blocked.getMessage())
                .contains("billing:8080", "firewall",
                        "apiscope.peer-proxy");
        var dns = HttpPeerTransport.failure(
                URI.create("http://billing:8080/apiscope"),
                new java.net.UnknownHostException("billing"), false);
        assertThat(dns.getMessage()).contains("could not be resolved",
                "internal DNS");
        var tls = HttpPeerTransport.failure(
                URI.create("https://billing:8443/apiscope"),
                new javax.net.ssl.SSLHandshakeException("bad cert"),
                false);
        assertThat(tls.getMessage()).contains("truststore");
    }

    @Test
    void proxyUrlWithOutOfRangePortIsRejected() {
        assertThat(com.apiscope.core.config.ApiScopeProperties
                .validProxyUrl("http://corp-proxy:99999")).isNull();
        assertThat(com.apiscope.core.config.ApiScopeProperties
                .validProxyUrl("http://corp-proxy:0")).isNull();
        assertThat(com.apiscope.core.config.ApiScopeProperties
                .validProxyUrl("http://corp-proxy:65535")).isNotNull();
        assertThat(com.apiscope.core.config.ApiScopeProperties
                .validProxyUrl("http://corp-proxy")).isNotNull();
        // Rejected configured proxy falls back to direct, never throws.
        var proxy = new PeerProxy("http://corp-proxy:99999",
                List.of(), Map.of());
        assertThat(proxy.forUri(PEER)).isEqualTo(Proxy.NO_PROXY);
    }

    @Test
    void malformedNoProxyPortEntryIsIgnoredNotThrown() {
        assertThat(PeerProxy.matchesAny(
                List.of("billing:99999999999999999999"), "billing", 8080))
                .isFalse();
        assertThat(PeerProxy.matchesAny(
                List.of("billing:99999"), "billing", 8080)).isFalse();
        assertThat(PeerProxy.matchesAny(
                List.of("billing:"), "billing", 8080)).isFalse();
        assertThat(PeerProxy.matchesAny(
                List.of("billing:8080"), "billing", 8080)).isTrue();
    }
}
