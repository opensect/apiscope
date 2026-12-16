package com.apiscope.core.llm.models;

/**
 * Everything a provider catalogue needs for one list-models call: the
 * resolved base URL and API key (from {@code apiscope.llm.*} properties /
 * environment, never hardcoded), plus the configured timeout and page
 * size. The key is for the upstream call only — it is masked in
 * {@code toString()} and must never be logged or returned to the UI.
 */
public record ModelCatalogRequest(
        String baseUrl,
        String apiKey,
        int timeoutSeconds,
        int pageSize) {

    @Override
    public String toString() {
        return "ModelCatalogRequest[baseUrl=" + baseUrl
                + ", apiKey=" + (apiKey == null ? "null" : "***")
                + ", timeoutSeconds=" + timeoutSeconds
                + ", pageSize=" + pageSize + "]";
    }
}
