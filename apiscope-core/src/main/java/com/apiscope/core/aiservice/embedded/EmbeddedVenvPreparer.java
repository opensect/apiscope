package com.apiscope.core.aiservice.embedded;

import com.apiscope.core.config.ApiScopeProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/**
 * Prepares the Python interpreter command for the embedded service.
 * sqlite-vec ships a native wheel, so dependencies cannot be vendored
 * portably inside the JAR; instead the pinned set is pip-installed
 * once into a venv keyed by requirements hash + Python version and
 * reused by every later start (warm starts skip pip entirely).
 * A file lock makes concurrent app instances share one install.
 */
final class EmbeddedVenvPreparer {

    private static final Logger log =
            LoggerFactory.getLogger(EmbeddedVenvPreparer.class);

    private final ApiScopeProperties.AiService.Embedded embedded;
    private final EmbeddedAiServiceManager.ProcessLauncher launcher;

    EmbeddedVenvPreparer(ApiScopeProperties.AiService.Embedded embedded,
                         EmbeddedAiServiceManager.ProcessLauncher launcher) {
        this.embedded = embedded;
        this.launcher = launcher;
    }

    List<String> prepare(PythonDiscovery.Interpreter interpreter,
                         EmbeddedBundleExtractor.Extracted extracted,
                         Path cacheRoot)
            throws IOException, InterruptedException {
        if (!embedded.installDependencies()) {
            return interpreter.command();
        }
        byte[] requirements = readBundleEntry(extracted.bundleFile(),
                "requirements-embedded.txt");
        String venvKey = EmbeddedBundleExtractor.sha256(requirements)
                .substring(0, 16) + "-py" + interpreter.version();
        Path venvs = cacheRoot.resolve("venvs");
        Path venv = venvs.resolve(venvKey);
        Path venvPython = venvPython(venv);
        if (ready(venv, venvPython)) {
            return List.of(venvPython.toString());
        }
        Files.createDirectories(venvs);
        Path lockFile = venvs.resolve(venvKey + ".lock");
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = FileLocks.acquire(channel,
                     Duration.ofSeconds(embedded.fileLockTimeoutSeconds()),
                     "prepare the AI service Python environment")) {
            if (ready(venv, venvPython)) {
                return List.of(venvPython.toString());
            }
            if (!Files.isRegularFile(venvPython)) {
                runChecked(interpreter.commandWith("-m", "venv",
                        venv.toString()),
                        "create Python virtual environment");
            }
            Path requirementsFile = venv.resolve(
                    "requirements-embedded.txt");
            Files.write(requirementsFile, requirements);
            log.info("[APIScope] Installing embedded AI service "
                    + "dependencies into the cache (one-time setup; "
                    + "later starts reuse them).");
            runChecked(List.of(venvPython.toString(), "-m", "pip",
                    "install", "--disable-pip-version-check", "--no-input",
                    "-r", requirementsFile.toString()),
                    "install AI service dependencies");
            Files.writeString(venv.resolve(".apiscope-ready"), venvKey,
                    StandardCharsets.UTF_8);
            return List.of(venvPython.toString());
        }
    }

    private static boolean ready(Path venv, Path venvPython) {
        return Files.isRegularFile(venvPython)
                && Files.isRegularFile(venv.resolve(".apiscope-ready"));
    }

    private static byte[] readBundleEntry(Path bundleFile, String entry)
            throws IOException {
        try (ZipFile zip = new ZipFile(bundleFile.toFile())) {
            var zipEntry = zip.getEntry(entry);
            if (zipEntry == null) {
                throw new IOException("Bundled AI service is missing "
                        + entry);
            }
            try (InputStream input = zip.getInputStream(zipEntry)) {
                return input.readAllBytes();
            }
        }
    }

    /**
     * Runs venv/pip with a minimal allowlisted environment (never the
     * host's wholesale), capturing stdout and stderr separately with
     * a byte cap so a chatty or wedged pip can neither deadlock on a
     * full pipe nor exhaust memory. Timeout/interrupt destroys the
     * whole process tree. Failure output is redacted and capped
     * before it reaches an exception message or the log.
     */
    private void runChecked(List<String> command, String action)
            throws IOException, InterruptedException {
        Process child = launcher.launch(command,
                ChildEnvironment.forPip(System.getenv()), null);
        int capBytes = Math.max(1024, embedded.maxLogLineLength() * 4);
        var stdout = captureCapped(child.getInputStream(), capBytes);
        var stderr = captureCapped(child.getErrorStream(), capBytes);
        boolean finished;
        try {
            finished = child.waitFor(embedded.startupTimeoutSeconds(),
                    TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            ProcessTrees.destroyTreeForcibly(child);
            throw ex;
        }
        if (!finished) {
            ProcessTrees.destroyTree(child, Duration.ofSeconds(5));
            throw new IOException("Timed out trying to " + action + ". "
                    + tail(stderr, stdout));
        }
        if (child.exitValue() != 0) {
            throw new IOException("Could not " + action + " (exit "
                    + child.exitValue() + "): " + tail(stderr, stdout));
        }
    }

    /** Redacted, capped tail of captured output for error messages. */
    private String tail(CompletableFuture<String> stderr,
                        CompletableFuture<String> stdout) {
        String combined = (stderr.join() + "\n" + stdout.join()).strip();
        return SecretRedactor.redact(combined, null,
                embedded.maxLogLineLength());
    }

    /** Drains a stream keeping only the last {@code capBytes} bytes. */
    static CompletableFuture<String> captureCapped(InputStream stream,
                                                   int capBytes) {
        return CompletableFuture.supplyAsync(() -> {
            java.io.ByteArrayOutputStream kept =
                    new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            try {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    kept.write(buffer, 0, read);
                    if (kept.size() > capBytes * 2) {
                        byte[] all = kept.toByteArray();
                        kept.reset();
                        kept.write(all, all.length - capBytes, capBytes);
                    }
                }
            } catch (IOException ignored) {
                // Child died; exit code carries the failure.
            }
            byte[] all = kept.toByteArray();
            int from = Math.max(0, all.length - capBytes);
            return new String(all, from, all.length - from,
                    StandardCharsets.UTF_8);
        });
    }

    static Path venvPython(Path venv) {
        boolean windows = System.getProperty("os.name", "")
                .toLowerCase().contains("win");
        return windows
                ? venv.resolve("Scripts").resolve("python.exe")
                : venv.resolve("bin").resolve("python");
    }
}
