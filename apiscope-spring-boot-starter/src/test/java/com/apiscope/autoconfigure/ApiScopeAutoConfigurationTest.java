package com.apiscope.autoconfigure;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.scanner.ApiMetadataScanner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starter auto-configuration: registers APIScope in a servlet web
 * app by default (and with {@code apiscope.enabled=true}), registers
 * nothing with {@code apiscope.enabled=false}, and ships the
 * AutoConfiguration.imports registration plus the embedded AI
 * service bundle. The AI service is disabled in these tests so no
 * Python child is launched; note the runner context has no Spring
 * MVC handler mapping, which also proves the scanner degrades
 * instead of failing startup.
 */
class ApiScopeAutoConfigurationTest {

    private final WebApplicationContextRunner runner =
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            ApiScopeAutoConfiguration.class))
                    .withPropertyValues(
                            "apiscope.ai-service.mode=disabled");

    @Test
    void registersByDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ApiScopeProperties.class);
            assertThat(context).hasSingleBean(AiServiceClient.class);
            assertThat(context).hasSingleBean(ApiMetadataScanner.class);
            assertThat(context)
                    .hasSingleBean(AggregatedEndpointRepository.class);
            assertThat(context.getBean(ApiScopeProperties.class)
                    .enabled()).isTrue();
        });
    }

    @Test
    void registersWhenExplicitlyEnabled() {
        runner.withPropertyValues("apiscope.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .hasSingleBean(ApiScopeProperties.class);
                    assertThat(context)
                            .hasSingleBean(AiServiceClient.class);
                });
    }

    @Test
    void registersNothingWhenDisabled() {
        runner.withPropertyValues("apiscope.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .doesNotHaveBean(ApiScopeProperties.class);
                    assertThat(context)
                            .doesNotHaveBean(AiServiceClient.class);
                    assertThat(context)
                            .doesNotHaveBean(ApiMetadataScanner.class);
                    assertThat(context).doesNotHaveBean(
                            AggregatedEndpointRepository.class);
                });
    }

    @Test
    void autoConfigurationImportsFileRegistersThisConfiguration()
            throws Exception {
        // The starter and flow modules each ship this file (Shade
        // appends them in the published JAR), so collect every copy
        // on the classpath.
        List<String> lines = new ArrayList<>();
        var resources = getClass().getClassLoader().getResources(
                "META-INF/spring/"
                        + "org.springframework.boot.autoconfigure."
                        + "AutoConfiguration.imports");
        while (resources.hasMoreElements()) {
            try (InputStream in = resources.nextElement().openStream()) {
                new String(in.readAllBytes(), StandardCharsets.UTF_8)
                        .lines().map(String::trim)
                        .filter(line -> !line.isEmpty()
                                && !line.startsWith("#"))
                        .forEach(lines::add);
            }
        }
        assertThat(lines).contains(
                "com.apiscope.autoconfigure.ApiScopeAutoConfiguration");
    }

    @Test
    void embeddedBundleResourceIsPresent() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(
                "/apiscope/embedded/apiscope-ai-service.pyz")) {
            assertThat(in).isNotNull();
            List<String> entries = new ArrayList<>();
            try (ZipInputStream zip = new ZipInputStream(in)) {
                for (var entry = zip.getNextEntry(); entry != null;
                     entry = zip.getNextEntry()) {
                    entries.add(entry.getName());
                }
            }
            assertThat(entries).contains("__main__.py",
                    "requirements-embedded.txt");
        }
    }
}
