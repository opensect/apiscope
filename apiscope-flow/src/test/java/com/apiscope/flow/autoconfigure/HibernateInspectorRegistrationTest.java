package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.sql.FlowStatementInspector;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** M12: SQL capture inspector exists in tracing-only mode too. */
class HibernateInspectorRegistrationTest {

    private final WebApplicationContextRunner runner =
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            ApiTracingAutoConfiguration.class));

    @Test
    void tracingOnlyRegistersStatementInspector() {
        runner.withPropertyValues("apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(FlowStatementInspector.class);
                    assertThat(context.getBeansOfType(
                            HibernatePropertiesCustomizer.class))
                            .containsKey("flowHibernatePropertiesCustomizer");
                });
    }

    @Test
    void masterSwitchOffRegistersNoInspector() {
        runner.withPropertyValues(
                        "apiscope.enabled=false",
                        "apiscope.tracing.enabled=true")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(FlowStatementInspector.class));
    }
}
