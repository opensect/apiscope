package com.apiscope.core.aiservice.embedded;

import com.apiscope.core.aiservice.AiServiceEndpointProvider;
import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class EmbeddedAiServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void pythonDiscoveryParsesAndRejectsOldVersions() {
        assertThat(PythonDiscovery.parseVersion("3.12.4\n"))
                .contains("3.12.4");
        assertThat(PythonDiscovery.supported("3.11.0")).isTrue();
        assertThat(PythonDiscovery.supported("3.10.9")).isFalse();
        var discovery = new PythonDiscovery((command, timeout) ->
                new PythonDiscovery.Result(0,
                        command.get(0).equals("py") ? "3.10.0" : "3.12.1"),
                true);
        assertThat(discovery.discover(null)).isPresent()
                .get().extracting(PythonDiscovery.Interpreter::command)
                .isEqualTo(List.of("python"));
        assertThat(discovery.candidates("C:\\Python312\\python.exe"))
                .containsExactly(List.of("C:\\Python312\\python.exe"));
    }

    @Test
    void extractionIsCachedByHashAndAtomic() throws Exception {
        byte[] bundle = bundleBytes("one");
        var extractor = new EmbeddedBundleExtractor(() -> bundle);
        var first = extractor.extract(tempDir);
        var second = extractor.extract(tempDir);
        assertThat(first.cacheHit()).isFalse();
        assertThat(second.cacheHit()).isTrue();
        assertThat(second.bundleFile()).isEqualTo(first.bundleFile());
        assertThat(Files.readAllBytes(second.bundleFile()))
                .isEqualTo(bundle);

        var changed = new EmbeddedBundleExtractor(() -> bundleBytes("two"))
                .extract(tempDir);
        assertThat(changed.versionDir()).isNotEqualTo(first.versionDir());
    }

    @Test
    void redactorHidesSecretsAndTruncates() {
        String line = "Authorization: Bearer abc.def apiKey=secret "
                + "AIza123456789012345678901234567890 token=launch-secret";
        String safe = SecretRedactor.redact(line, "launch-secret", 80);
        assertThat(safe).doesNotContain("abc.def", "secret",
                "AIza123", "launch-secret");
        assertThat(safe.length()).isLessThanOrEqualTo(92);
    }

    @Test
    void restartDelayBacksOff() {
        var embedded = ApiScopeProperties.AiService.Embedded.defaults();
        assertThat(EmbeddedAiServiceManager.restartDelayMillis(1, embedded))
                .isBetween(1000L, 1250L);
        assertThat(EmbeddedAiServiceManager.restartDelayMillis(10, embedded))
                .isBetween(30000L, 37500L);
    }

    @Test
    void managerLaunchesWithArgumentArrayRandomTokenAndShutsDown()
            throws Exception {
        byte[] bundle = bundleBytes("service");
        List<List<String>> commands = new ArrayList<>();
        List<Map<String, String>> environments = new ArrayList<>();
        FakeProcess process = new FakeProcess();
        var manager = new EmbeddedAiServiceManager(settings(tempDir),
                new PythonDiscovery((command, timeout) ->
                        new PythonDiscovery.Result(0, "3.12.1"), false),
                new EmbeddedBundleExtractor(() -> bundle),
                (command, environment, workingDirectory) -> {
                    commands.add(command);
                    environments.add(environment);
                    if (command.contains("-c")) {
                        // Pre-provisioned dependency import check:
                        // exits 0 immediately.
                        FakeProcess check = new FakeProcess();
                        check.alive = false;
                        return check;
                    }
                    return process;
                },
                (baseUri, token, timeout) -> true);
        try {
            awaitState(manager, AiServiceEndpointProvider.State.READY);
            // Import check first, then the service launch; both are
            // argument arrays, never a shell.
            assertThat(commands).hasSize(2);
            assertThat(commands.get(0)).contains("-I", "-c");
            assertThat(commands.get(1)).contains("-I", "-B");
            assertThat(commands.get(1).get(commands.get(1).size() - 1))
                    .endsWith("apiscope-ai-service.pyz");
            assertThat(environments.get(1))
                    .containsEntry("APISCOPE_AI_HOST", "127.0.0.1")
                    .containsKey("APISCOPE_AI_TOKEN")
                    .containsKey("APISCOPE_SQLITE_VEC_PATH");
            assertThat(manager.snapshot().token())
                    .isEqualTo(environments.get(1).get("APISCOPE_AI_TOKEN"))
                    .hasSizeGreaterThan(30);
            assertThat(manager.diagnostics().toString())
                    .doesNotContain(manager.snapshot().token());
        } finally {
            manager.shutdown();
        }
        assertThat(process.destroyed).isTrue();
    }

    @Test
    void missingPythonDegradesWithPlainEnglishMessage() throws Exception {
        var manager = new EmbeddedAiServiceManager(settings(tempDir),
                new PythonDiscovery((command, timeout) -> {
                    throw new IOException("not found");
                }, false),
                new EmbeddedBundleExtractor(() -> bundleBytes("x")),
                (command, environment, workingDirectory) -> {
                    throw new AssertionError("must not launch");
                },
                (baseUri, token, timeout) -> false);
        try {
            awaitState(manager,
                    AiServiceEndpointProvider.State.UNAVAILABLE);
            assertThat(manager.snapshot().message())
                    .contains("Python 3.11", "mode=external");
        } finally {
            manager.shutdown();
        }
    }

    private static ApiScopeProperties.AiService settings(Path cacheDir) {
        var embedded = new ApiScopeProperties.AiService.Embedded(
                false, cacheDir.toString(), "python3", 0, false,
                10, 5, 20, 0, 0, 0, 1, 2000);
        return new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                ApiScopeProperties.AiService.DEFAULT_BASE_URL, null,
                embedded, ApiScopeProperties.AiService.Resilience.defaults(),
                2, 120, 300, 2, 5, 5, 60, 0);
    }

    private static void awaitState(EmbeddedAiServiceManager manager,
                                   AiServiceEndpointProvider.State state)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (manager.snapshot().state() == state) return;
            Thread.sleep(10);
        }
        throw new AssertionError("state never became " + state
                + ": " + manager.snapshot());
    }

    private static byte[] bundleBytes(String marker) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("__main__.py"));
            zip.write("# main\n".getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("apiscope_ai/__main__.py"));
            zip.write(("# " + marker + "\n").getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("requirements-embedded.txt"));
            zip.write("uvicorn==0.58.0\n".getBytes());
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static final class FakeProcess extends Process {
        volatile boolean alive = true;
        volatile boolean destroyed;

        @Override public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }
        @Override public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }
        @Override public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }
        @Override public int waitFor() throws InterruptedException {
            while (alive) Thread.sleep(5);
            return 0;
        }
        @Override public boolean waitFor(long timeout, TimeUnit unit)
                throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (alive && System.nanoTime() < deadline) Thread.sleep(5);
            return !alive;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return 0;
        }
        @Override public void destroy() {
            destroyed = true;
            alive = false;
        }
        @Override public Process destroyForcibly() {
            destroy();
            return this;
        }
        @Override public boolean isAlive() { return alive; }
        @Override public long pid() { return 4242; }
    }
}
