package com.apiscope.core.port;

import java.util.List;

/**
 * Domain port for context retrieval from the vector store.
 * Zero Spring AI imports — implemented by {@link com.apiscope.core.infrastructure.VectorStoreAdapter}.
 * To swap backends (SimpleVectorStore → PGVector, Chroma, etc.), write a new {@code @Primary} implementation.
 */
public interface VectorStorePort {

    /** Returns the top-K most semantically relevant text chunks for the given question. */
    List<String> findRelevantContext(String question, int topK);

    /** One retrieved document with its metadata and similarity score (nullable). */
    record RetrievedDocument(String text, java.util.Map<String, Object> metadata, Double score) {}

    /**
     * Top-K documents with metadata/scores, for hybrid retrieval. The
     * default wraps {@link #findRelevantContext} so existing custom
     * implementations keep working unchanged.
     */
    default List<RetrievedDocument> findRelevantDocuments(String question, int topK) {
        return findRelevantContext(question, topK).stream()
                .map(text -> new RetrievedDocument(text, java.util.Map.of(), null))
                .toList();
    }

    /**
     * Deletes documents by ID (used to remove stale endpoints on reindex).
     * Default implementation throws so existing custom implementations keep
     * compiling but fail loudly instead of silently keeping stale documents.
     */
    default void deleteByIds(List<String> documentIds) {
        throw new UnsupportedOperationException(
                "deleteByIds is not implemented by this VectorStorePort");
    }
}
