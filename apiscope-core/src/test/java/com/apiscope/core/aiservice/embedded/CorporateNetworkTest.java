package com.apiscope.core.aiservice.embedded;

import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Corporate/firewall first-run setup: pip index/proxy/CA properties
 * reach pip (and only pip), offline wheelhouse installs never touch
 * the network, and misconfiguration fails with a plain remedy.
 */
class CorporateNetworkTest {

    @TempDir
    Path tempDir;

    private static ApiScopeProperties.AiService.Embedded embedded(
            String pipIndexUrl, String wheelhouseDir, boolean offline) {
        return new ApiScopeProperties.AiService.Embedded(
                false, null, null, 0, true, 600, 50, 1000, 3, 1, 30, 5,
                2000, 2, 60, 300, 100,
                pipIndexUrl, "https://extra.example/simple",
                "pypi.example", "/etc/ssl/corp-ca.pem",
                "http://proxy.example:3128", wheelhouseDir, offline);
    }

    @Test
    void pipPropertiesOverrideEnvironmentWithoutLeakingSecrets() {
        Map<String, String> host = Map.of(
                "PATH", "/usr/bin",
                "PIP_INDEX_URL", "https://env.example/simple",
                "HTTPS_PROXY", "http://env-proxy.example:8080",
                "GEMINI_API_KEY", "gemini-key",
                "DATABASE_PASSWORD", "hunter2");
        Map<String, String> pip = ChildEnvironment.forPip(host,
                embedded("https://pypi.example/simple", null, false));
        assertThat(pip)
                .containsEntry("PIP_INDEX_URL",
                        "https://pypi.example/simple")
                .containsEntry("PIP_EXTRA_INDEX_URL",
                        "https://extra.example/simple")
                .containsEntry("PIP_TRUSTED_HOST", "pypi.example")
                .containsEntry("PIP_CERT", "/etc/ssl/corp-ca.pem")
                .containsEntry("PIP_PROXY",
                        "http://proxy.example:3128")
                .doesNotContainKeys("GEMINI_API_KEY",
                        "DATABASE_PASSWORD", "PIP_NO_INDEX");
    }

    @Test
    void offlineModeForbidsNetworkIndex() {
        Map<String, String> pip = ChildEnvironment.forPip(
                Map.of("PATH", "/usr/bin"),
                embedded(null, "/opt/wheelhouse", true));
        assertThat(pip).containsEntry("PIP_NO_INDEX", "1");
    }

    @Test
    void wheelhouseInstallCommandIsOffline() {
        List<String> command = EmbeddedVenvPreparer.pipInstallCommand(
                Path.of("/cache/venv/bin/python"),
                Path.of("/cache/venv/requirements-embedded.txt"),
                Path.of("/opt/wheelhouse"));
        assertThat(command).containsSubsequence(
                "--no-index", "--find-links", "/opt/wheelhouse");
        assertThat(command).doesNotContain("sh", "bash", "cmd");
    }

    @Test
    void onlineInstallCommandHasNoOfflineFlags() {
        List<String> command = EmbeddedVenvPreparer.pipInstallCommand(
                Path.of("/cache/venv/bin/python"),
                Path.of("/cache/venv/requirements-embedded.txt"), null);
        assertThat(command).doesNotContain("--no-index", "--find-links");
    }

    @Test
    void offlineWithoutWheelhouseFailsWithPlainRemedy() {
        var preparer = new EmbeddedVenvPreparer(
                embedded(null, null, true),
                (command, environment, dir) -> {
                    throw new AssertionError("must not launch pip");
                });
        var interpreter = new PythonDiscovery.Interpreter(
                List.of("python3"), "3.12.1");
        var extracted = new EmbeddedBundleExtractor.Extracted(
                tempDir.resolve("apiscope-ai-service.pyz"), tempDir,
                "hash", false);
        assertThatThrownBy(() -> preparer.prepare(interpreter, extracted,
                tempDir))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("wheelhouse-dir",
                        "install-dependencies=false");
    }

    @Test
    void missingWheelhouseDirectoryFailsWithPlainRemedy() {
        var preparer = new EmbeddedVenvPreparer(
                embedded(null, tempDir.resolve("nope").toString(), true),
                (command, environment, dir) -> {
                    throw new AssertionError("must not launch pip");
                });
        var interpreter = new PythonDiscovery.Interpreter(
                List.of("python3"), "3.12.1");
        var extracted = new EmbeddedBundleExtractor.Extracted(
                tempDir.resolve("apiscope-ai-service.pyz"), tempDir,
                "hash", false);
        assertThatThrownBy(() -> preparer.prepare(interpreter, extracted,
                tempDir))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("wheelhouse", "build_wheelhouse.py");
    }

    @Test
    void emptyWheelhouseFailsWithPlainRemedy() throws Exception {
        Path empty = Files.createDirectory(tempDir.resolve("empty"));
        var preparer = new EmbeddedVenvPreparer(
                embedded(null, empty.toString(), true),
                (command, environment, dir) -> {
                    throw new AssertionError("must not launch pip");
                });
        var interpreter = new PythonDiscovery.Interpreter(
                List.of("python3"), "3.12.1");
        var extracted = new EmbeddedBundleExtractor.Extracted(
                tempDir.resolve("apiscope-ai-service.pyz"), tempDir,
                "hash", false);
        assertThatThrownBy(() -> preparer.prepare(interpreter, extracted,
                tempDir))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no wheels");
    }

    @Test
    void pipUrlsWithCredentialsNeverPrint() {
        var embedded = embedded(
                "https://user:p4ss@pypi.example/simple", null, false);
        assertThat(embedded.toString())
                .doesNotContain("p4ss", "user:")
                .contains("pipIndexUrl=set", "pipProxy=set");
    }

    @Test
    void invalidPipIndexUrlIsUnset() {
        assertThat(embedded("ftp://pypi.example", null, false)
                .pipIndexUrl()).isNull();
        assertThat(embedded("not a url", null, false)
                .pipIndexUrl()).isNull();
    }
}
