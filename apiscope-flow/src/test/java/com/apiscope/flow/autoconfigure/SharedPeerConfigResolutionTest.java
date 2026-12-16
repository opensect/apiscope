package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.tracing.PeerCollector;
import com.apiscope.flow.tracing.TracingProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared {@code apiscope.peers}/{@code apiscope.peer-token} resolution for
 * tracing (flow has no core dependency, so this goes through the Binder).
 */
class SharedPeerConfigResolutionTest {

    private TracingProperties tracing(List<String> peers, String token) {
        return new TracingProperties(true, null, peers, token, 1.0, 10000, 2);
    }

    @Test
    void sharedPeersAndTokenWinOverTracingOnes() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.peers[0]",
                        "billing=http://billing.internal:8080")
                .withProperty("apiscope.peers[1]",
                        "http://users.internal:8080")
                .withProperty("apiscope.peer-token", "shared-secret");
        TracingProperties resolved = ApiTracingAutoConfiguration
                .resolveEffectivePeers(
                        tracing(List.of("legacy=http://legacy.internal:8080"),
                                "legacy-secret"),
                        environment);

        assertThat(resolved.peers()).containsExactly(
                "billing=http://billing.internal:8080",
                "http://users.internal:8080");
        assertThat(resolved.peerToken()).isEqualTo("shared-secret");
        assertThat(new PeerCollector(resolved).peerCount()).isEqualTo(2);
        assertThat(resolved.toString()).doesNotContain("shared-secret");
    }

    @Test
    void tracingPeersAndTokenAreFallbackWhenSharedUnset() {
        TracingProperties resolved = ApiTracingAutoConfiguration
                .resolveEffectivePeers(
                        tracing(List.of("legacy=http://legacy.internal:8080"),
                                "legacy-secret"),
                        new MockEnvironment());

        assertThat(resolved.peers())
                .containsExactly("legacy=http://legacy.internal:8080");
        assertThat(resolved.peerToken()).isEqualTo("legacy-secret");
    }

    @Test
    void commaSeparatedSharedPeersBindAsList() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.peers",
                        "billing=http://billing.internal:8080,"
                                + "users=http://users.internal:8080");

        TracingProperties resolved = ApiTracingAutoConfiguration
                .resolveEffectivePeers(tracing(List.of(), null), environment);

        assertThat(resolved.peers()).hasSize(2);
        assertThat(new PeerCollector(resolved).peerCount()).isEqualTo(2);
    }
}
