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
}
