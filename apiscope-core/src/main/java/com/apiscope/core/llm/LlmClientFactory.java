package com.apiscope.core.llm;

import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Builds live chat/embedding clients for one provider from a resolved
 * {@link LlmSettings.Side}. Implemented once per provider, inside that
 * provider's own configuration file in the starter, and registered as a
 * bean only when the provider's client library is on the classpath —
 * so runtime configuration from the UI can construct any provider the
 * host app actually carries, and honestly reports the missing
 * dependency for the rest.
 *
 * <p>Construction must not make network calls and must never log the
 * API key in the side. The usage recorder is passed so runtime-built
 * clients count usage exactly like startup-built ones.</p>
 */
public interface LlmClientFactory {

    /** Provider property value this factory serves, e.g. {@code "gemini"}. */
    String provider();

    /** Chat client for the side, exposed only as APIScope's {@link LlmPort}. */
    LlmPort createChat(LlmSettings.Side side, LlmUsageRecorder usageRecorder);

    /**
     * Embedding model for the side. Only called for providers that
     * support embeddings; chat-only providers may throw
     * {@link UnsupportedOperationException}.
     */
    EmbeddingModel createEmbedding(LlmSettings.Side side);
}
