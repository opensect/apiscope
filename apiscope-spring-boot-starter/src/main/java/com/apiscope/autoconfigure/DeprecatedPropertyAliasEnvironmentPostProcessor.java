package com.apiscope.autoconfigure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Deprecated alias for the pre-rename {@code agentic.docs.*} property
 * prefix: every {@code agentic.docs.X} value is exposed as
 * {@code apiscope.X} at the lowest precedence, so existing user
 * configuration keeps working and {@code apiscope.*} always wins when both
 * are set. Logs one deprecation warning when the alias is used.
 *
 * <p>Registered via {@code META-INF/spring.factories}. Runs last so
 * {@code application.properties} / config data are already loaded.</p>
 */
public class DeprecatedPropertyAliasEnvironmentPostProcessor
        implements EnvironmentPostProcessor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(
            DeprecatedPropertyAliasEnvironmentPostProcessor.class);

    static final String LEGACY_PREFIX = "agentic.docs.";
    static final String CURRENT_PREFIX = "apiscope.";
    static final String SOURCE_NAME = "apiscopeDeprecatedAgenticDocsAlias";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment,
                                       SpringApplication application) {
        Map<String, Object> aliases = new LinkedHashMap<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String name : enumerable.getPropertyNames()) {
                    if (name.startsWith(LEGACY_PREFIX)) {
                        String current = CURRENT_PREFIX
                                + name.substring(LEGACY_PREFIX.length());
                        aliases.putIfAbsent(current, enumerable.getProperty(name));
                    }
                }
            }
        }
        if (!aliases.isEmpty()) {
            environment.getPropertySources()
                    .addLast(new MapPropertySource(SOURCE_NAME, aliases));
            log.warn("[APIScope] Deprecated agentic.docs.* properties detected ({}); "
                    + "they are honoured as aliases for apiscope.* — please migrate, "
                    + "the alias may be removed in a future major version.",
                    aliases.keySet());
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
