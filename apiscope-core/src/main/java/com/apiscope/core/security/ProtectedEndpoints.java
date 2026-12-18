package com.apiscope.core.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The mutating/costly APIScope endpoints that are protected by default.
 *
 * <p>Two groups, each with its own explicit remote-access opt-out. Neither
 * opt-out implies the other: {@code apiscope.flow.allow-remote-access=true}
 * opens only the execute endpoints, and
 * {@code apiscope.security.allow-remote-admin=true} opens only reindex and
 * mock-data generation. Read-only endpoints (status, endpoints, metrics,
 * models, trace/span reads) are deliberately not listed here and keep their
 * existing behaviour.</p>
 */
public final class ProtectedEndpoints {

    /** Header carrying the optional admin token for protected endpoints. */
    public static final String ADMIN_TOKEN_HEADER = "X-ApiScope-Admin-Token";

    public static final String REINDEX_PATH = "/apiscope/api/admin/reindex";
    public static final String MOCK_DATA_PATH = "/apiscope/api/testing/mock-data";
    public static final String TESTING_EXECUTE_PATH = "/apiscope/api/testing/execute";
    public static final String FLOW_EXECUTE_PATH = "/apiscope/api/flow/execute";
    /** AI provider configuration from the UI, proxied to the AI service. */
    public static final String LLM_CONFIG_CHAT_PATH = "/apiscope/api/llm/config/chat";
    public static final String LLM_CONFIG_EMBEDDING_PATH = "/apiscope/api/llm/config/embedding";
    public static final String LLM_CONFIG_CHAT_CLEAR_PATH = "/apiscope/api/llm/config/chat/clear";
    public static final String LLM_CONFIG_EMBEDDING_CLEAR_PATH = "/apiscope/api/llm/config/embedding/clear";
    /** Model listing with a key entered in the UI (key in POST body only). */
    public static final String LLM_MODELS_PATH = "/apiscope/api/llm/models";
    /** Clearing AI usage counters. */
    public static final String LLM_USAGE_RESET_PATH = "/apiscope/api/llm/usage/reset";
    /** Read endpoint peer services fetch; peer-token checked when configured. */
    public static final String ENDPOINTS_PATH = "/apiscope/api/endpoints";

    /** Protection group: decides which opt-out property applies. */
    public enum Group {
        /** Reindex + mock-data; opt-out {@code apiscope.security.allow-remote-admin}. */
        ADMIN("apiscope.security.allow-remote-admin"),
        /** Testing/flow execute; opt-out {@code apiscope.flow.allow-remote-access}. */
        EXECUTE("apiscope.flow.allow-remote-access");

        private final String optOutProperty;

        Group(String optOutProperty) {
            this.optOutProperty = optOutProperty;
        }

        public String optOutProperty() {
            return optOutProperty;
        }
    }

    private static final Map<String, Group> BY_PATH = Map.ofEntries(
            Map.entry(REINDEX_PATH, Group.ADMIN),
            Map.entry(MOCK_DATA_PATH, Group.ADMIN),
            Map.entry(TESTING_EXECUTE_PATH, Group.EXECUTE),
            Map.entry(FLOW_EXECUTE_PATH, Group.EXECUTE),
            Map.entry(LLM_CONFIG_CHAT_PATH, Group.ADMIN),
            Map.entry(LLM_CONFIG_EMBEDDING_PATH, Group.ADMIN),
            Map.entry(LLM_CONFIG_CHAT_CLEAR_PATH, Group.ADMIN),
            Map.entry(LLM_CONFIG_EMBEDDING_CLEAR_PATH, Group.ADMIN),
            Map.entry(LLM_MODELS_PATH, Group.ADMIN),
            Map.entry(LLM_USAGE_RESET_PATH, Group.ADMIN));

    private ProtectedEndpoints() {
    }

    /**
     * All protected paths, for interceptor registration. Trailing-slash
     * variants are included so the interceptor also runs for
     * {@code .../execute/} (the controller itself still 404s there).
     */
    public static List<String> paths() {
        List<String> paths = new ArrayList<>(BY_PATH.keySet());
        BY_PATH.keySet().forEach(path -> paths.add(path + "/"));
        return List.copyOf(paths);
    }

    /**
     * The protection group for a request, or empty when the request is not a
     * protected call. Only {@code POST} is protected (that is the only method
     * these endpoints accept); a single trailing slash is tolerated so a
     * {@code .../execute/} variant cannot slip past the check.
     */
    public static Optional<Group> groupFor(String method, String path) {
        if (method == null || path == null || !"POST".equalsIgnoreCase(method)) {
            return Optional.empty();
        }
        String normalised = RequestPaths.normalise(path);
        if (normalised.length() > 1 && normalised.endsWith("/")) {
            normalised = normalised.substring(0, normalised.length() - 1);
        }
        return Optional.ofNullable(BY_PATH.get(normalised));
    }
}
