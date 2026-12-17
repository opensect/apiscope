package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelCatalog;
import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogException;
import com.apiscope.core.llm.models.ModelCatalogRequest;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lists Gemini models via Google's native
 * {@code GET {base}/v1beta/models} API (richer details — display name,
 * description, token limits, supported methods — than the
 * OpenAI-compatible list), sending the key in the {@code x-goog-api-key}
 * header, never in the URL. Follows {@code pageSize}/{@code pageToken}
 * pagination until the full catalogue is merged, with a page cap so a
 * misbehaving upstream cannot loop forever.
 *
 * <p>The configured base URL is the OpenAI-compatible one
 * ({@code https://generativelanguage.googleapis.com/v1beta/openai/} by
 * default, overridable via {@code apiscope.llm.base-url}); the native
 * endpoint is derived by dropping a trailing {@code /openai} segment, and
 * appending {@code /v1beta} when the base has no version segment.</p>
 */
public final class GeminiModelCatalog implements LlmModelCatalog {

    /** Safety cap on pagination; pageSize × this bounds the catalogue size. */
    static final int MAX_PAGES = 20;

    private final ModelCatalogHttp http;
    private final GeminiModelsParser parser;

    public GeminiModelCatalog() {
        this(ModelCatalogHttp.jdk(), new GeminiModelsParser());
    }

    GeminiModelCatalog(ModelCatalogHttp http, GeminiModelsParser parser) {
        this.http = http;
        this.parser = parser;
    }

    @Override
    public String provider() {
        return "gemini";
    }

    @Override
    public List<LlmModelInfo> listModels(ModelCatalogRequest request) {
        if (request.apiKey() == null || request.apiKey().isBlank()) {
            throw new ModelCatalogException(
                    ModelCatalogException.Kind.NOT_CONFIGURED,
                    "No Gemini API key is configured — set apiscope.llm.api-key "
                            + "or the GEMINI_API_KEY environment variable, "
                            + "then try again.");
        }
        String endpoint = nativeModelsEndpoint(request.baseUrl());
        Map<String, String> headers = Map.of("x-goog-api-key", request.apiKey());
        int pageSize = Math.max(1, Math.min(1000, request.pageSize()));
        // One overall deadline for the whole pagination, not a fresh
        // timeout per page (20 pages x timeout could block for minutes).
        long deadlineNanos = System.nanoTime()
                + java.util.concurrent.TimeUnit.SECONDS
                        .toNanos(Math.max(1, request.timeoutSeconds()));
        List<LlmModelInfo> models = new ArrayList<>();
        String pageToken = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            long remainingMs = java.util.concurrent.TimeUnit.NANOSECONDS
                    .toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) {
                throw new ModelCatalogException(
                        ModelCatalogException.Kind.UNREACHABLE,
                        "Gemini timed out while listing models — check the "
                                + "network connection and the configured base "
                                + "URL, then retry.");
            }
            int pageTimeoutSeconds = (int) Math.max(1,
                    (remainingMs + 999) / 1000);
            String url = endpoint + "?pageSize=" + pageSize
                    + (pageToken == null ? ""
                            : "&pageToken=" + URLEncoder.encode(pageToken, StandardCharsets.UTF_8));
            GeminiModelsParser.Page parsed = parser.parsePage(
                    http.get(url, headers, pageTimeoutSeconds, "Gemini"));
            models.addAll(parsed.models());
            pageToken = parsed.nextPageToken();
            if (pageToken == null) return List.copyOf(models);
        }
        throw new ModelCatalogException(ModelCatalogException.Kind.UPSTREAM_ERROR,
                "Gemini returned too many model pages to list safely — "
                        + "increase apiscope.llm.models-page-size and try again.");
    }

    /** Derives {@code .../v1beta/models} from the configured base URL. */
    static String nativeModelsEndpoint(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.endsWith("/openai")) {
            base = base.substring(0, base.length() - "/openai".length());
        }
        if (base.endsWith("/v1beta") || base.endsWith("/v1") || base.endsWith("/v1alpha")) {
            return base + "/models";
        }
        return base + "/v1beta/models";
    }
}
