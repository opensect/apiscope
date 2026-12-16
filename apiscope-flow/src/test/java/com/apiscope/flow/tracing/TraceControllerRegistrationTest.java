package com.apiscope.flow.tracing;

import com.apiscope.flow.autoconfigure.ApiTracingAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression test: the distributed-trace endpoints must be registered as
 * Spring MVC handler methods when tracing is enabled. TraceController was
 * originally declared with a bare {@code @RequestMapping} (no stereotype),
 * which unit tests calling it directly could not catch — live, both
 * endpoints returned 404.
 */
class TraceControllerRegistrationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ApiTracingAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class));

    @Test
    void traceEndpointsAreRegisteredWhenTracingEnabled() {
        runner.withPropertyValues("apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(TraceController.class);
                    RequestMappingHandlerMapping mapping =
                            context.getBean(RequestMappingHandlerMapping.class);
                    assertThat(mapping.getHandlerMethods().keySet())
                            .anySatisfy(info -> assertThat(info.getPatternValues())
                                    .contains("/apiscope/api/flow/traces/{traceId}"))
                            .anySatisfy(info -> assertThat(info.getPatternValues())
                                    .contains("/apiscope/api/flow/spans/{traceId}"));
                });
    }

    @Test
    void traceControllerAbsentWhenTracingDisabled() {
        runner.run(context ->
                assertThat(context).doesNotHaveBean(TraceController.class));
    }
}
