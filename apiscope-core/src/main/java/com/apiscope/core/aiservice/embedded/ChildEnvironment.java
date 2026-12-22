package com.apiscope.core.aiservice.embedded;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Allowlisted environment for child processes. The host JVM's whole
 * environment is never handed to the Python service or to pip: host
 * secrets that APIScope does not need (database passwords, cloud
 * credentials, unrelated API keys) must not leak into a child just
 * because it was launched from this app.
 *
 * <p>The service allowlist keeps what the Python service legitimately
 * reads: OS basics, locale/TLS/proxy settings, its own
 * {@code APISCOPE_*} configuration and the provider key variables it
 * documents. Launch-specific values (host, port, per-launch token,
 * index path, parent PID) are applied last and always win over
 * anything inherited. The pip allowlist is smaller still: OS basics,
 * proxy/TLS settings and pip's own index configuration.</p>
 */
final class ChildEnvironment {

    private static final Set<String> OS_BASICS = Set.of(
            "PATH", "PATHEXT", "HOME", "USERPROFILE", "HOMEDRIVE",
            "HOMEPATH", "LOCALAPPDATA", "APPDATA", "SYSTEMROOT", "WINDIR", "COMSPEC", "TEMP", "TMP",
            "TMPDIR", "LANG", "LANGUAGE", "LC_ALL", "LC_CTYPE", "TZ",
            "SSL_CERT_FILE", "SSL_CERT_DIR", "REQUESTS_CA_BUNDLE",
            "CURL_CA_BUNDLE", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY",
            "http_proxy", "https_proxy", "no_proxy");

    private static final Set<String> PROVIDER_KEYS = Set.of(
            "GEMINI_API_KEY", "GOOGLE_API_KEY", "OPENAI_API_KEY",
            "GROQ_API_KEY", "OLLAMA_BASE_URL");

    private static final Set<String> PIP_SETTINGS = Set.of(
            "PIP_INDEX_URL", "PIP_EXTRA_INDEX_URL", "PIP_TRUSTED_HOST",
            "PIP_CERT", "PIP_CLIENT_CERT", "PIP_PROXY");

    private ChildEnvironment() {
    }

    /** Environment for the embedded AI service child. */
    static Map<String, String> forService(Map<String, String> hostEnv,
                                          Map<String, String> overrides) {
        Map<String, String> environment = new LinkedHashMap<>();
        hostEnv.forEach((name, value) -> {
            if (OS_BASICS.contains(name) || PROVIDER_KEYS.contains(name)
                    || name.startsWith("APISCOPE_")) {
                environment.put(name, value);
            }
        });
        // Python path hijacking from the host environment never applies.
        environment.remove("PYTHONPATH");
        environment.remove("PYTHONHOME");
        environment.putAll(overrides);
        return Map.copyOf(environment);
    }

    /** Minimal environment for venv creation and pip installs. */
    static Map<String, String> forPip(Map<String, String> hostEnv) {
        Map<String, String> environment = new LinkedHashMap<>();
        hostEnv.forEach((name, value) -> {
            if (OS_BASICS.contains(name) || PIP_SETTINGS.contains(name)) {
                environment.put(name, value);
            }
        });
        environment.put("PYTHONDONTWRITEBYTECODE", "1");
        environment.put("PIP_DISABLE_PIP_VERSION_CHECK", "1");
        environment.put("PIP_NO_INPUT", "1");
        return Map.copyOf(environment);
    }
}
