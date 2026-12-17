package com.apiscope.autoconfigure;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** Deprecated agentic.docs.* → apiscope.* property alias. */
class DeprecatedPropertyAliasTest {

    private final DeprecatedPropertyAliasEnvironmentPostProcessor processor =
            new DeprecatedPropertyAliasEnvironmentPostProcessor();

    @Test
    @DisplayName("legacy agentic.docs.* values are exposed as apiscope.*")
    void legacyProperties_areAliased() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("agentic.docs.enabled", "false")
                .withProperty("agentic.docs.llm.provider", "groq");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getProperty("apiscope.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("apiscope.llm.provider")).isEqualTo("groq");
    }

    @Test
    @DisplayName("apiscope.* wins when both prefixes are set")
    void currentProperties_winOverLegacy() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("agentic.docs.enabled", "false")
                .withProperty("apiscope.enabled", "true");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getProperty("apiscope.enabled")).isEqualTo("true");
    }

    @Test
    @DisplayName("no legacy properties: environment is left untouched")
    void noLegacyProperties_noAliasSource() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.enabled", "true");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getPropertySources().contains(
                DeprecatedPropertyAliasEnvironmentPostProcessor.SOURCE_NAME)).isFalse();
        assertThat(environment.getProperty("apiscope.enabled")).isEqualTo("true");
    }

    @Test
    @DisplayName("env-var style AGENTIC_DOCS_* aliases are honoured")
    void envVarStyle_areAliased() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("AGENTIC_DOCS_ENABLED", "false")
                .withProperty("AGENTIC_DOCS_FLOW_ALLOW_REMOTE_ACCESS", "true")
                .withProperty("AGENTIC_DOCS_LLM_PROVIDER", "groq");

        processor.postProcessEnvironment(environment, null);

        assertThat(environment.getProperty("apiscope.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("apiscope.flow.allow-remote-access"))
                .isEqualTo("true");
        assertThat(environment.getProperty("apiscope.llm.provider"))
                .isEqualTo("groq");
    }

    @Test
    @DisplayName("runs after config data, not at lowest precedence")
    void order_afterConfigData() {
        assertThat(processor.getOrder())
                .isGreaterThan(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
                .isLessThan(org.springframework.core.Ordered.LOWEST_PRECEDENCE);
    }
}
