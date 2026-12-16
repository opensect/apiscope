package com.apiscope.core.testing;

import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.testing.MockDataException.Kind;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LlmMockDataServiceTest {

    @SuppressWarnings("unchecked")
    private LlmMockDataService service(LlmPort llm, LlmProviderInfo info) {
        ObjectProvider<LlmPort> llmProvider = mock(ObjectProvider.class);
        when(llmProvider.getIfAvailable()).thenReturn(llm);
        ObjectProvider<LlmProviderInfo> infoProvider = mock(ObjectProvider.class);
        when(infoProvider.getIfAvailable()).thenReturn(info);
        return new LlmMockDataService(llmProvider, infoProvider,
                new MockPromptBuilder(), new MockResponseParser());
    }

    private LlmPort llmReturning(String output) {
        return new LlmPort() {
            @Override
            public String complete(String system, String context, String question) {
                return output;
            }

            @Override
            public Flux<String> stream(String system, String context, String question) {
                return Flux.just(output);
            }
        };
    }

    private LlmProviderInfo groqInfo(boolean apiKeyConfigured) {
        return new LlmProviderInfo(
                new LlmProviderInfo.Side("groq", "llama-3.3-70b-versatile",
                        true, apiKeyConfigured),
                new LlmProviderInfo.Side("ollama", "nomic-embed-text", false, false));
    }

    @Test
    void noLlmConfiguredIs503NotFallbackValues() {
        assertThatThrownBy(() -> service(null, null)
                .generate(MockDataTestSupport.createUserEndpoint()))
                .isInstanceOf(MockDataException.class)
                .satisfies(ex -> {
                    MockDataException mockEx = (MockDataException) ex;
                    assertThat(mockEx.kind()).isEqualTo(Kind.NOT_CONFIGURED);
                    assertThat(mockEx.kind().kind()).isEqualTo("llm-not-configured");
                    assertThat(mockEx.kind().status()).isEqualTo(503);
                    assertThat(mockEx.getMessage())
                            .contains("no LLM is configured")
                            .contains("apiscope.llm.provider");
                });
    }

    @Test
    void missingApiKeyNamesProviderAndHowToConfigure() {
        assertThatThrownBy(() -> service(null, groqInfo(false))
                .generate(MockDataTestSupport.createUserEndpoint()))
                .isInstanceOf(MockDataException.class)
                .satisfies(ex -> {
                    MockDataException mockEx = (MockDataException) ex;
                    assertThat(mockEx.kind()).isEqualTo(Kind.NOT_CONFIGURED);
                    assertThat(mockEx.getMessage())
                            .contains("'groq'")
                            .contains("no API key")
                            .contains("apiscope.llm.api-key");
                });
    }

    @Test
    void llmValuesAreUsedExactlyAsGenerated() {
        MockDataResponse response = service(llmReturning("""
                {"pathParams":{"id":"9"},"queryParams":{"notify":"true","source":"web"},
                 "headers":{"Content-Type":"application/json"},
                 "body":{"name":"Ada Lovelace","email":"ada.lovelace@example.com",
                         "age":36,"password":"invented-by-llm",
                         "address":{"city":"Pune","zipCode":"411001"},
                         "tags":["beta","early-access"]}}
                """), groqInfo(true)).generate(MockDataTestSupport.createUserEndpoint());

        assertThat(response.source()).isEqualTo("llm");
        assertThat(response.provider()).isEqualTo("groq");
        assertThat(response.values().pathParams()).containsEntry("id", "9");
        assertThat(response.values().body())
                .containsEntry("name", "Ada Lovelace")
                .containsEntry("age", 36L)
                // Secret-looking fields are forced to placeholders.
                .containsEntry("password", "test-password-123");
    }

    @Test
    void garbageLlmOutputIs502Invalid() {
        assertThatThrownBy(() -> service(llmReturning("Sure! Use id 1 and name Test."),
                null).generate(MockDataTestSupport.createUserEndpoint()))
                .isInstanceOf(MockDataException.class)
                .satisfies(ex -> {
                    MockDataException mockEx = (MockDataException) ex;
                    assertThat(mockEx.kind()).isEqualTo(Kind.LLM_INVALID);
                    assertThat(mockEx.kind().kind()).isEqualTo("llm-invalid");
                    assertThat(mockEx.kind().status()).isEqualTo(502);
                });
    }

    @Test
    void incompleteLlmOutputIs502InvalidNotGapFilled() {
        // Missing query params and most body fields: rejected, never filled.
        assertThatThrownBy(() -> service(llmReturning("""
                {"pathParams":{"id":"9"},"queryParams":{},
                 "headers":{},"body":{"name":"Ada Lovelace"}}
                """), groqInfo(true)).generate(MockDataTestSupport.createUserEndpoint()))
                .isInstanceOf(MockDataException.class)
                .satisfies(ex -> assertThat(((MockDataException) ex).kind())
                        .isEqualTo(Kind.LLM_INVALID));
    }

    @Test
    void llmFailureIs502ErrorWithoutLeakingDetails() {
        LlmPort failing = new LlmPort() {
            @Override
            public String complete(String system, String context, String question) {
                throw new IllegalStateException("connection refused to secret-host");
            }

            @Override
            public Flux<String> stream(String system, String context, String question) {
                return Flux.error(new IllegalStateException("down"));
            }
        };

        assertThatThrownBy(() -> service(failing, groqInfo(true))
                .generate(MockDataTestSupport.getUserEndpoint()))
                .isInstanceOf(MockDataException.class)
                .satisfies(ex -> {
                    MockDataException mockEx = (MockDataException) ex;
                    assertThat(mockEx.kind()).isEqualTo(Kind.LLM_ERROR);
                    assertThat(mockEx.kind().kind()).isEqualTo("llm-error");
                    assertThat(mockEx.kind().status()).isEqualTo(502);
                    assertThat(mockEx.getMessage())
                            .contains("groq")
                            .doesNotContain("secret-host");
                });
    }

    @Test
    void hostProvidedLlmReportsNullProvider() {
        MockDataResponse response = service(
                llmReturning("{\"pathParams\":{\"id\":\"3\"}}"), LlmProviderInfo.host())
                .generate(MockDataTestSupport.getUserEndpoint());

        assertThat(response.source()).isEqualTo("llm");
        assertThat(response.provider()).isNull();
        assertThat(response.values().pathParams()).containsEntry("id", "3");
    }
}
