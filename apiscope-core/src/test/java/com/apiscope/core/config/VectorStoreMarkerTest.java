package com.apiscope.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class VectorStoreMarkerTest {

    @TempDir
    Path tempDir;

    private String storePath() {
        return tempDir.resolve("store.json").toString();
    }

    @Test
    void markerRecordsEmbeddingIdentityAndEmptyIdSet() throws Exception {
        VectorStoreMarker.write(storePath(), "fingerprint-1",
                "ollama|nomic-embed-text", Set.of());

        var marker = VectorStoreMarker.read(storePath());

        // Empty ID set (cleared index) is a valid, complete marker.
        assertThat(marker).isPresent();
        assertThat(marker.get().fingerprint()).isEqualTo("fingerprint-1");
        assertThat(marker.get().embeddingIdentity())
                .isEqualTo("ollama|nomic-embed-text");
        assertThat(marker.get().documentIds()).isEmpty();
    }

    @Test
    void oldMarkerWithoutIdentityReadsWithNullIdentity() throws Exception {
        Files.writeString(Path.of(storePath() + ".meta"),
                "fingerprint=abc\nsome-id\n");

        var marker = VectorStoreMarker.read(storePath());

        assertThat(marker).isPresent();
        assertThat(marker.get().embeddingIdentity()).isNull();
        assertThat(marker.get().documentIds()).containsExactly("some-id");
    }

    @Test
    void deleteRemovesMarker() throws Exception {
        VectorStoreMarker.write(storePath(), "fp", "host|unknown", Set.of("id"));
        assertThat(VectorStoreMarker.exists(storePath())).isTrue();

        VectorStoreMarker.delete(storePath());

        assertThat(VectorStoreMarker.exists(storePath())).isFalse();
        assertThat(VectorStoreMarker.read(storePath())).isEmpty();
    }
}
