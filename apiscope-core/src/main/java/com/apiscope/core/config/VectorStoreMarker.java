package com.apiscope.core.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Sidecar marker recording what the vector store is known to contain.
 *
 * <p>Written next to the vector-store file (as {@code <path>.meta}) only after
 * documents have been successfully embedded and persisted. Its presence — not
 * the mere existence of the store file — is the proof that the store holds
 * valid, complete data. It records the endpoint fingerprint (so unchanged
 * endpoints can skip re-ingestion on startup) and the ingested document IDs
 * (so stale documents can be deleted on the next reindex, even across
 * restarts).</p>
 *
 * <p>Internal helper; not part of the public API.</p>
 */
public final class VectorStoreMarker {

    private static final Logger log = LoggerFactory.getLogger(VectorStoreMarker.class);
    private static final String FINGERPRINT_PREFIX = "fingerprint=";
    private static final String EMBEDDING_PREFIX = "embedding=";

    /**
     * Parsed marker contents: endpoint fingerprint, the embedding
     * identity that produced the vectors ({@code null} in markers written
     * by older versions — those are re-ingested once), plus ingested
     * document IDs (possibly empty: a cleared index is a valid state).
     */
    public record Marker(String fingerprint, String embeddingIdentity,
                         Set<String> documentIds) {

        /** Compatibility constructor predating the embedding identity. */
        public Marker(String fingerprint, Set<String> documentIds) {
            this(fingerprint, null, documentIds);
        }
    }

    private VectorStoreMarker() {}

    public static File markerFile(String vectorStorePath) {
        return new File(vectorStorePath + ".meta");
    }

    public static boolean exists(String vectorStorePath) {
        return markerFile(vectorStorePath).isFile();
    }

    /** Reads the marker, returning empty if it is missing or unreadable/corrupt. */
    public static Optional<Marker> read(String vectorStorePath) {
        File file = markerFile(vectorStorePath);
        if (!file.isFile()) return Optional.empty();
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            String fingerprint = null;
            String embeddingIdentity = null;
            Set<String> ids = new LinkedHashSet<>();
            for (String line : lines) {
                String trimmed = line.strip();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith(FINGERPRINT_PREFIX)) {
                    fingerprint = trimmed.substring(FINGERPRINT_PREFIX.length()).strip();
                } else if (trimmed.startsWith(EMBEDDING_PREFIX)) {
                    embeddingIdentity = trimmed
                            .substring(EMBEDDING_PREFIX.length()).strip();
                } else {
                    ids.add(trimmed);
                }
            }
            // An empty ID set is valid (index cleared after the last
            // endpoint disappeared); only a missing fingerprint is not.
            if (fingerprint == null || fingerprint.isEmpty()) {
                log.warn("[APIScope] Ignoring incomplete vector store marker at {}", file.getAbsolutePath());
                return Optional.empty();
            }
            return Optional.of(new Marker(fingerprint,
                    embeddingIdentity == null || embeddingIdentity.isEmpty()
                            ? null : embeddingIdentity,
                    Set.copyOf(ids)));
        } catch (IOException ex) {
            log.warn("[APIScope] Could not read vector store marker at {}: {}",
                    file.getAbsolutePath(), ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Writes the marker via a temp file + move so a crash mid-write cannot
     * leave a half-written marker claiming the store is valid.
     */
    /** Writes a marker without an embedding identity (older callers). */
    public static void write(String vectorStorePath, String fingerprint, Set<String> documentIds)
            throws IOException {
        write(vectorStorePath, fingerprint, null, documentIds);
    }

    public static void write(String vectorStorePath, String fingerprint,
                             String embeddingIdentity, Set<String> documentIds)
            throws IOException {
        Path target = markerFile(vectorStorePath).toPath().toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);

        StringBuilder content = new StringBuilder();
        content.append(FINGERPRINT_PREFIX).append(fingerprint).append('\n');
        if (embeddingIdentity != null && !embeddingIdentity.isBlank()) {
            content.append(EMBEDDING_PREFIX).append(embeddingIdentity.strip())
                    .append('\n');
        }
        documentIds.stream().sorted().forEach(id -> content.append(id).append('\n'));

        Path temp = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temp, content.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Deletes the marker, if present. Used when a marker write fails (a
     * stale previous marker must not vouch for a store it does not
     * describe) and when the store is quarantined. Never throws.
     */
    public static void delete(String vectorStorePath) {
        try {
            Files.deleteIfExists(markerFile(vectorStorePath).toPath());
        } catch (IOException | RuntimeException ex) {
            log.warn("[APIScope] Could not delete vector store marker at {}: {}",
                    markerFile(vectorStorePath).getAbsolutePath(), ex.getMessage());
        }
    }
}
