package com.apiscope.autoconfigure.llm.models;

/** Groq model catalogue: {@code GET https://api.groq.com/openai/v1/models}. */
public final class GroqModelCatalog extends OpenAiCompatibleModelCatalog {

    public GroqModelCatalog() {
        super();
    }

    GroqModelCatalog(ModelCatalogHttp http) {
        super(http);
    }

    @Override
    public String provider() {
        return "groq";
    }

    @Override
    protected String providerLabel() {
        return "Groq";
    }
}
