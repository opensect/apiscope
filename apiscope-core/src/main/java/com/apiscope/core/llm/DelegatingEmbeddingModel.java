package com.apiscope.core.llm;

import com.apiscope.core.llm.usage.LlmUsageRecorder;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.function.Supplier;

/**
 * Embedding model whose delegate can be swapped at runtime (LLM settings
 * from the UI) without rebuilding the vector store that holds it.
 *
 * <p>The delegate is the runtime-configured model when one is set,
 * otherwise the startup model (APIScope-constructed for a selected
 * provider, or the host app's own bean). With neither, embed calls fail
 * with a plain-English message instead of a stack-trace mystery, and
 * ingestion records that as the index failure reason.</p>
 *
 * <p>Usage counting: {@link #call} counts one request and records token
 * numbers when the provider reports them; {@link #embed(Document)}
 * (the path {@code SimpleVectorStore.add} uses, one call per document)
 * counts one request with tokens unavailable, because that API returns
 * only the vector. {@code embed(String)} keeps the interface default,
 * which routes through {@link #call}, so query embeddings are counted
 * once with usage where reported.</p>
 *
 * <p>Deliberately never registered as a bean: host code injecting
 * {@code EmbeddingModel} by type must not become ambiguous.</p>
 */
public class DelegatingEmbeddingModel implements EmbeddingModel {

    /** Provider/model labels for usage counting, read at call time. */
    public record Labels(String provider, String model) {
    }

    private final Supplier<EmbeddingModel> delegateSupplier;
    private final Supplier<Labels> labelsSupplier;
    private final LlmUsageRecorder usageRecorder;

    public DelegatingEmbeddingModel(Supplier<EmbeddingModel> delegateSupplier,
                                    Supplier<Labels> labelsSupplier,
                                    LlmUsageRecorder usageRecorder) {
        this.delegateSupplier = delegateSupplier;
        this.labelsSupplier = labelsSupplier;
        this.usageRecorder = usageRecorder;
    }

    /** True when a delegate exists and embed calls can be served. */
    public boolean hasDelegate() {
        return delegateSupplier.get() != null;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        EmbeddingModel delegate = requireDelegate();
        try {
            EmbeddingResponse response = delegate.call(request);
            recordSuccess(response);
            return response;
        } catch (RuntimeException ex) {
            recordError();
            throw ex;
        }
    }

    @Override
    public float[] embed(Document document) {
        EmbeddingModel delegate = requireDelegate();
        try {
            float[] vector = delegate.embed(document);
            recordSuccess(null);
            return vector;
        } catch (RuntimeException ex) {
            recordError();
            throw ex;
        }
    }

    @Override
    public int dimensions() {
        EmbeddingModel delegate = delegateSupplier.get();
        // 0 = unknown; only used for observation metadata. Never embed a
        // probe text here (that would spend a provider call).
        return delegate == null ? 0 : delegate.dimensions();
    }

    private EmbeddingModel requireDelegate() {
        EmbeddingModel delegate = delegateSupplier.get();
        if (delegate == null) {
            throw new IllegalStateException(
                    "No embedding model is configured — set one in the LLM "
                            + "settings (gear icon) or via apiscope.llm.* "
                            + "properties, then reindex.");
        }
        return delegate;
    }

    private void recordSuccess(EmbeddingResponse response) {
        if (usageRecorder == null) return;
        Usage usage = response == null || response.getMetadata() == null
                ? null : response.getMetadata().getUsage();
        Labels labels = labelsSupplier.get();
        usageRecorder.recordSuccess(labels.provider(), labels.model(), "embedding",
                usage == null ? null : new LlmUsageRecorder.Tokens(
                        toLong(usage.getPromptTokens()),
                        toLong(usage.getCompletionTokens()),
                        toLong(usage.getTotalTokens())));
    }

    private void recordError() {
        if (usageRecorder == null) return;
        Labels labels = labelsSupplier.get();
        usageRecorder.recordError(labels.provider(), labels.model(), "embedding");
    }

    private static Long toLong(Integer value) {
        return value == null ? null : value.longValue();
    }
}
