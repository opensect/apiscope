package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.apiscope.core.peers.PeerTestSupport.props;
import static org.assertj.core.api.Assertions.assertThat;

class PeerConfigParserTest {

    @Test
    void labelledAndUnlabelledPeersGetSafeDisplayLabels() {
        var peers = PeerConfigParser.parse(List.of(
                "billing=http://billing.internal:8080/",
                "http://users.internal:8080",
                "orders=https://orders.internal:8443/api/"));

        assertThat(peers).extracting(PeerConfig::displayLabel)
                .containsExactly("billing", "peer-2", "orders");
        assertThat(peers.get(0).baseUrl()).isEqualTo("http://billing.internal:8080");
        assertThat(peers.get(2).baseUrl())
                .isEqualTo("https://orders.internal:8443/api");
        // Display labels and toString never expose host names.
        assertThat(peers.toString()).doesNotContain("internal");
    }

    @Test
    void invalidEntriesAreSkippedNotFatal() {
        var peers = PeerConfigParser.parse(List.of(
                "ftp://files.internal:21",
                "http://user:secret@evil.internal:8080",
                "http://host.internal:8080/path?token=abc",
                "http://host.internal:8080/path#fragment",
                "not a url",
                "bad label=http://host.internal:8080",
                "",
                "ok=http://ok.internal:8080"));

        assertThat(peers).extracting(PeerConfig::displayLabel)
                .containsExactly("ok");
    }

    @Test
    void duplicateBaseUrlsFetchOnceWithFirstLabel() {
        var peers = PeerConfigParser.parse(List.of(
                "billing=http://billing.internal:8080",
                "again=http://billing.internal:8080/"));

        assertThat(peers).hasSize(1);
        assertThat(peers.get(0).displayLabel()).isEqualTo("billing");
    }

    @Test
    void sharedPeersAndTokenWinOverTracingOnes() {
        ApiScopeProperties shared = props(
                List.of("shared=http://shared.internal:8080"), "shared-token",
                List.of("legacy=http://legacy.internal:8080"), "legacy-token",
                ApiScopeProperties.Index.defaults(), "./store.json");
        assertThat(shared.effectivePeers())
                .containsExactly("shared=http://shared.internal:8080");
        assertThat(shared.effectivePeerToken()).isEqualTo("shared-token");
        assertThat(shared.toString())
                .doesNotContain("shared-token").doesNotContain("shared.internal");
    }

    @Test
    void tracingPeersAndTokenAreTheFallback() {
        ApiScopeProperties legacyOnly = props(
                List.of(), null,
                List.of("legacy=http://legacy.internal:8080"), "legacy-token",
                ApiScopeProperties.Index.defaults(), "./store.json");
        assertThat(legacyOnly.effectivePeers())
                .containsExactly("legacy=http://legacy.internal:8080");
        assertThat(legacyOnly.effectivePeerToken()).isEqualTo("legacy-token");
    }
}
