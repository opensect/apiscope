package com.apiscope.autoconfigure.llm.models;

/** OpenAI model catalogue: {@code GET https://api.openai.com/v1/models}. */
public final class OpenAiModelCatalog extends OpenAiCompatibleModelCatalog {

    public OpenAiModelCatalog() {
        super();
    }

    OpenAiModelCatalog(ModelCatalogHttp http) {
        super(http);
    }

    @Override
    public String provider() {
        return "openai";
    }

    @Override
    protected String providerLabel() {
        return "OpenAI";
    }
}
