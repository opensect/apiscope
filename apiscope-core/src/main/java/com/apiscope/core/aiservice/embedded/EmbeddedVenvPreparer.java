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
import java.util.ArrayList;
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

    /** The network-download warning is shown once per JVM. */
    private static final java.util.concurrent.atomic.AtomicBoolean
            WARNED_NETWORK_INSTALL =
            new java.util.concurrent.atomic.AtomicBoolean();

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
            verifyPreProvisioned(interpreter.command());
            return interpreter.command();
        }
        Path wheelhouse = validatedWheelhouse();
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
                        "create Python virtual environment",
                        "the Python installation may lack venv/ensurepip "
                                + "(common in minimal corporate images); "
                                + "install the full Python 3.11+ or "
                                + "pre-provision dependencies and set "
                                + "install-dependencies=false.");
            }
            Path requirementsFile = venv.resolve(
                    "requirements-embedded.txt");
            Files.write(requirementsFile, requirements);
            if (wheelhouse == null) {
                // First network install: say plainly, once, that
                // dependencies are about to be downloaded. The
                // wheelhouse/offline and pre-provisioned paths never
                // reach this branch and are unchanged.
                if (WARNED_NETWORK_INSTALL.compareAndSet(false, true)) {
                    log.warn("[APIScope] The embedded AI service needs "
                            + "its Python dependencies, so they will now "
                            + "be downloaded once (from the configured "
                            + "pip index, or PyPI by default) into a "
                            + "local cache; later starts reuse them and "
                            + "download nothing. To avoid any download, "
                            + "use a local wheelhouse "
                            + "(apiscope.ai-service.embedded."
                            + "wheelhouse-dir with offline=true) or "
                            + "pre-provision the Python environment and "
                            + "set install-dependencies=false.");
                }
            } else {
                log.info("[APIScope] Installing embedded AI service "
                        + "dependencies into the cache (one-time setup; "
                        + "later starts reuse them).");
            }
            runChecked(pipInstallCommand(venvPython, requirementsFile,
                    wheelhouse),
                    "install AI service dependencies",
                    "Check the network, proxy and pip index settings "
                            + "(apiscope.ai-service.embedded.pip-*), or "
                            + "use a local wheelhouse "
                            + "(apiscope.ai-service.embedded."
                            + "wheelhouse-dir) so no download is needed.");
            Files.writeString(venv.resolve(".apiscope-ready"), venvKey,
                    StandardCharsets.UTF_8);
            return List.of(venvPython.toString());
        }
    }

    /**
     * Offline/corporate first run: when a wheelhouse directory is
     * configured, pip installs only from it ({@code --no-index
     * --find-links}) and never touches the network. {@code offline}
     * without a wheelhouse is a configuration error with a plain
     * remedy instead of a doomed download attempt behind a firewall.
     */
    private Path validatedWheelhouse() throws IOException {
        if (embedded.wheelhouseDir() == null) {
            if (embedded.offline()) {
                throw new IOException("Embedded AI service offline mode "
                        + "is on but no wheelhouse is configured. Set "
                        + "apiscope.ai-service.embedded.wheelhouse-dir "
                        + "to a directory of dependency wheels (see "
                        + "apiscope-ai-service/tools/build_wheelhouse.py), "
                        + "pre-provision the Python environment and set "
                        + "install-dependencies=false, or turn offline "
                        + "mode off.");
            }
            return null;
        }
        Path wheelhouse = Path.of(embedded.wheelhouseDir());
        if (!Files.isDirectory(wheelhouse)) {
            throw new IOException("The configured AI service wheelhouse "
                    + "directory does not exist: " + wheelhouse
                    + ". Build it with apiscope-ai-service/tools/"
                    + "build_wheelhouse.py on a machine with network "
                    + "access and copy it here.");
        }
        try (var entries = Files.list(wheelhouse)) {
            if (entries.noneMatch(entry -> entry.getFileName()
                    .toString().endsWith(".whl"))) {
                throw new IOException("The configured AI service "
                        + "wheelhouse directory contains no wheels: "
                        + wheelhouse + ". Build it with "
                        + "apiscope-ai-service/tools/build_wheelhouse.py.");
            }
        }
        return wheelhouse;
    }

    /** Pip install command; wheelhouse mode is fully offline. */
    static List<String> pipInstallCommand(Path venvPython,
                                          Path requirementsFile,
                                          Path wheelhouse) {
        List<String> command = new ArrayList<>(List.of(
                venvPython.toString(), "-m", "pip", "install",
                "--disable-pip-version-check", "--no-input",
                "--no-warn-script-location"));
        if (wheelhouse != null) {
            command.addAll(List.of("--no-index", "--find-links",
                    wheelhouse.toString()));
        }
        command.addAll(List.of("-r", requirementsFile.toString()));
        return List.copyOf(command);
    }

    /**
     * Pre-provisioned mode ({@code install-dependencies=false}):
     * prove the configured Python can import the AI service
     * dependencies, so a missing package fails here with a plain
     * remedy instead of as an opaque child crash loop.
     */
    private void verifyPreProvisioned(List<String> pythonCommand)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(pythonCommand);
        command.addAll(List.of("-I", "-c",
                "import uvicorn, httpx, sqlite_vec"));
        runChecked(command, "find the AI service dependencies in the "
                        + "configured Python",
                "install-dependencies=false expects uvicorn, httpx and "
                        + "sqlite-vec already installed for that Python "
                        + "(pip install -r requirements-embedded.txt, or "
                        + "from a local wheelhouse), or set "
                        + "install-dependencies=true.",
                Math.min(60, embedded.startupTimeoutSeconds()));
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
        runChecked(command, action, null,
                embedded.startupTimeoutSeconds());
    }

    private void runChecked(List<String> command, String action,
                            String hint)
            throws IOException, InterruptedException {
        runChecked(command, action, hint,
                embedded.startupTimeoutSeconds());
    }

    private void runChecked(List<String> command, String action,
                            String hint, int timeoutSeconds)
            throws IOException, InterruptedException {
        Process child = launcher.launch(command,
                ChildEnvironment.forPip(System.getenv(), embedded), null);
        int capBytes = Math.max(1024, embedded.maxLogLineLength() * 4);
        var stdout = captureCapped(child.getInputStream(), capBytes);
        var stderr = captureCapped(child.getErrorStream(), capBytes);
        boolean finished;
        try {
            finished = child.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            ProcessTrees.destroyTreeForcibly(child);
            throw ex;
        }
        if (!finished) {
            ProcessTrees.destroyTree(child, Duration.ofSeconds(5));
            throw new IOException("Timed out trying to " + action + ". "
                    + tail(stderr, stdout) + hintSuffix(hint));
        }
        if (child.exitValue() != 0) {
            throw new IOException("Could not " + action + " (exit "
                    + child.exitValue() + "): " + tail(stderr, stdout)
                    + hintSuffix(hint));
        }
    }

    private static String hintSuffix(String hint) {
        return hint == null || hint.isBlank() ? "" : " Hint: " + hint;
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
