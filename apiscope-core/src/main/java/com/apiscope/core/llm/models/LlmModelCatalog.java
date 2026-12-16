package com.apiscope.core.llm.models;

import java.util.List;

/**
 * Lists the models one provider's API key can use, by calling that
 * provider's own list-models API. Implemented once per provider in the
 * starter's provider area and discovered via
 * {@link java.util.ServiceLoader} (see {@link LlmModelCatalogs}), exactly
 * like {@code LlmProviderDefinition} — adding model listing for a new
 * provider means one new small implementation plus one registration line,
 * with no edits to the controller, service, or other providers.
 *
 * <p>Implementations return models with the configured markers unset;
 * sorting and configured-model marking are the catalog service's job.
 * Failures are reported as {@link ModelCatalogException} with
 * plain-English messages that never contain the API key.</p>
 */
public interface LlmModelCatalog {

    /** Provider property value this catalogue serves, e.g. {@code "gemini"}. */
    String provider();

    /** All models the request's key can use (all pages merged). */
    List<LlmModelInfo> listModels(ModelCatalogRequest request);
}
