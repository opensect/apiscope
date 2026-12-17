package com.apiscope.core.config;

import com.apiscope.core.llm.LlmSettings;

/**
 * Identity of the embedding setup that produced the persisted vectors:
 * provider + model (resolved, so provider defaults count). Recorded in
 * the {@link VectorStoreMarker}; when it changes — for example the user
 * switches {@code apiscope.llm.embedding-model} — the old vectors are not
 * trusted and endpoints are re-ingested once, instead of silently serving
 * vectors from a different model (possibly with a different dimension).
 *
 * <p>For a host-provided embedding model the provider is {@code host} and
 * the model is whatever {@code apiscope.llm.embedding-model} says (or
 * {@code unknown}); APIScope cannot see inside the host bean, so swapping
 * the host model class under the same configuration is not detected —
 * delete the vector-store file (or trigger a reindex) after such a swap.
 * The dimension is not probed: Spring AI's {@code dimensions()} embeds a
 * test text, which would spend a provider call at startup.</p>
 */
public final class EmbeddingIdentity {

    private EmbeddingIdentity() {
    }

    /** Current embedding identity for these properties; never null/blank. */
    public static String of(ApiScopeProperties properties) {
        if (properties == null) return "host|unknown";
        LlmSettings.Side embedding = LlmSettings
                .resolve(properties.llm(), System::getenv).embedding();
        String provider = embedding.provider() == null
                ? "host" : embedding.provider();
        String model = embedding.model();
        if (model == null || model.isBlank()) {
            model = properties.llm() == null
                    ? null : properties.llm().embeddingModel();
        }
        return provider + "|" + (model == null || model.isBlank()
                ? "unknown" : model.trim());
    }
}
