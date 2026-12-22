package com.apiscope.core.aiservice.embedded;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Extracts the bundled Python zipapp exactly once per content hash.
 * A single deflated .pyz file (service + vendored pure-Python deps)
 * keeps extraction O(1) files instead of thousands, and Python runs it
 * directly — no pip, no venv, no site-packages scan on the happy path.
 */
final class EmbeddedBundleExtractor {

    static final String BUNDLE_RESOURCE =
            "/apiscope/embedded/apiscope-ai-service.pyz";
    static final String BUNDLE_FILE = "apiscope-ai-service.pyz";

    interface BundleSource {
        byte[] load() throws IOException;
    }

    record Extracted(Path bundleFile, Path versionDir, String hash,
                     boolean cacheHit) {}

    private final BundleSource source;

    EmbeddedBundleExtractor() {
        this(EmbeddedBundleExtractor::loadClasspathBundle);
    }

    EmbeddedBundleExtractor(BundleSource source) {
        this.source = source;
    }

    Extracted extract(Path cacheRoot) throws IOException {
        try {
            return extract(cacheRoot, Duration.ofMinutes(5));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while extracting the "
                    + "bundled AI service.", ex);
        }
    }

    Extracted extract(Path cacheRoot, Duration lockTimeout)
            throws IOException, InterruptedException {
        byte[] bundle = source.load();
        validateBundle(bundle);
        String hash = sha256(bundle);
        Path versionDir = cacheRoot.resolve(hash.substring(0, 16));
        Path target = versionDir.resolve(BUNDLE_FILE);
        Files.createDirectories(cacheRoot);
        restrictPermissions(cacheRoot, true);
        Path lockFile = cacheRoot.resolve(".extract.lock");
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = FileLocks.acquire(channel, lockTimeout,
                     "extract the bundled AI service")) {
            if (Files.isRegularFile(target)
                    && sha256(Files.readAllBytes(target)).equals(hash)) {
                return new Extracted(target, versionDir, hash, true);
            }
            Files.createDirectories(versionDir);
            restrictPermissions(versionDir, true);
            Path temp = Files.createTempFile(versionDir, ".bundle-", ".tmp");
            try {
                Files.write(temp, bundle);
                restrictPermissions(temp, false);
                moveAtomically(temp, target);
            } finally {
                Files.deleteIfExists(temp);
            }
            restrictPermissions(target, false);
            return new Extracted(target, versionDir, hash, false);
        }
    }

    static Path defaultCacheRoot() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home", "");
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData, "APIScope", "ai-service");
            }
            if (!home.isBlank()) {
                return Path.of(home, "AppData", "Local", "APIScope",
                        "ai-service");
            }
        } else if (!home.isBlank()) {
            String xdg = System.getenv("XDG_CACHE_HOME");
            if (xdg != null && !xdg.isBlank()) {
                return Path.of(xdg, "apiscope", "ai-service");
            }
            return Path.of(home, ".cache", "apiscope", "ai-service");
        }
        String user = System.getProperty("user.name", "user")
                .replaceAll("[^A-Za-z0-9._-]", "_");
        return Path.of(System.getProperty("java.io.tmpdir"),
                "apiscope-ai-service-" + user);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static byte[] loadClasspathBundle() throws IOException {
        try (InputStream input = EmbeddedBundleExtractor.class
                .getResourceAsStream(BUNDLE_RESOURCE)) {
            if (input == null) {
                throw new IOException("Bundled AI service resource "
                        + BUNDLE_RESOURCE + " is missing from the starter JAR");
            }
            return input.readAllBytes();
        }
    }

    private static void validateBundle(byte[] bundle) throws IOException {
        if (bundle.length < 4 || bundle[0] != 'P' || bundle[1] != 'K') {
            throw new IOException("Bundled AI service is not a zipapp");
        }
        Path temp = Files.createTempFile("apiscope-bundle-check-", ".pyz");
        try {
            Files.write(temp, bundle);
            try (ZipFile zip = new ZipFile(temp.toFile())) {
                if (zip.getEntry("__main__.py") == null
                        || zip.getEntry("apiscope_ai/__main__.py") == null) {
                    throw new IOException(
                            "Bundled AI service zipapp is incomplete");
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void moveAtomically(Path temp, Path target)
            throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void restrictPermissions(Path path, boolean directory) {
        try {
            Set<PosixFilePermission> permissions = directory
                    ? Set.of(PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE)
                    : Set.of(PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows/non-POSIX: user-profile cache ACLs apply.
        }
    }
}
