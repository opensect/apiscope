package com.apiscope.sample.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Normalises {@code sample.downstream.base-url} in the environment before
 * anything binds it.
 *
 * <p>Why this exists: the RestTemplate/RestClient/WebClient clients read
 * the URL from {@link DownstreamProperties} (trimmed, trailing slash
 * stripped, validated), but OpenFeign resolves its {@code url} placeholder
 * straight from the raw environment. Without this step a configured
 * {@code http://host:8081/} would reach Feign un-normalised while every
 * other client used the cleaned value — same property, two behaviours.
 * Rewriting the property here means every consumer sees one value.
 * Validation (scheme/host) still happens in {@link DownstreamProperties},
 * which fails startup with a clear message on a bad URL.</p>
 */
public class DownstreamUrlEnvironmentPostProcessor
        implements EnvironmentPostProcessor, Ordered {

    static final String PROPERTY = "sample.downstream.base-url";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment,
                                       SpringApplication application) {
        String raw = environment.getProperty(PROPERTY);
        if (raw == null) {
            return;
        }
        String normalised = DownstreamProperties.normaliseBaseUrl(raw);
        if (!normalised.equals(raw)) {
            environment.getPropertySources().addFirst(new MapPropertySource(
                    "sampleDownstreamNormalised", Map.of(PROPERTY, normalised)));
        }
    }

    @Override
    public int getOrder() {
        // After config-data loading so application.properties is visible.
        return Ordered.LOWEST_PRECEDENCE;
    }
}
