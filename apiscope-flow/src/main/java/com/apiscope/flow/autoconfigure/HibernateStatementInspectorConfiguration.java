package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.sql.FlowStatementInspector;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Registers the Hibernate {@link FlowStatementInspector} that feeds SQL
 * capture. Imported by both the Flow Tracer auto-configuration and the
 * tracing auto-configuration (M12), so db spans work in tracing-only
 * mode too, not just when the Flow UI is enabled. Bean names and
 * {@code @ConditionalOnMissingBean} guards make double import (both
 * features on) register everything exactly once.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(EnabledConditions.FlowOrTracingEnabled.class)
@ConditionalOnClass(name = "org.hibernate.resource.jdbc.spi.StatementInspector")
class HibernateStatementInspectorConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(HibernateStatementInspectorConfiguration.class);

    private static final String STATEMENT_INSPECTOR_KEY =
            "hibernate.session_factory.statement_inspector";

    @Bean
    @ConditionalOnMissingBean(value = FlowStatementInspector.class,
            name = "flowStatementInspector")
    public FlowStatementInspector flowStatementInspector() {
        return new FlowStatementInspector();
    }

    /**
     * Register Flow's inspector without silently discarding a host
     * inspector: if one is already configured (instance, class or class
     * name — all forms Hibernate accepts), Flow's inspector chains to it
     * and returns its result. If an existing inspector cannot be
     * instantiated for chaining, it is left untouched (host SQL rewriting
     * keeps working; Flow SQL capture is disabled) rather than replaced.
     * Ordered last so host customizers run first.
     */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    @ConditionalOnMissingBean(name = "flowHibernatePropertiesCustomizer")
    public HibernatePropertiesCustomizer flowHibernatePropertiesCustomizer(
            FlowStatementInspector inspector) {
        return props -> {
            Object existing = props.get(STATEMENT_INSPECTOR_KEY);
            if (existing == null || existing == inspector
                    || existing instanceof FlowStatementInspector) {
                if (existing == null) {
                    props.put(STATEMENT_INSPECTOR_KEY, inspector);
                }
                return;
            }
            StatementInspector delegate = asStatementInspector(existing);
            if (delegate != null) {
                props.put(STATEMENT_INSPECTOR_KEY,
                        new FlowStatementInspector(delegate));
                log.info("Flow: chaining Hibernate statement inspector {} "
                        + "so host SQL handling and Flow capture both run",
                        existing.getClass().getName());
            } else {
                log.warn("Flow: existing Hibernate statement inspector ({}) "
                        + "could not be chained; leaving it in place and "
                        + "disabling Flow SQL capture", existing);
            }
        };
    }

    /** Resolve an existing inspector configured as instance, Class or class name. */
    private StatementInspector asStatementInspector(Object existing) {
        if (existing instanceof StatementInspector statementInspector) {
            return statementInspector;
        }
        try {
            Class<?> type;
            if (existing instanceof Class<?> clazz) {
                type = clazz;
            } else if (existing instanceof String className) {
                type = Class.forName(className);
            } else {
                return null;
            }
            if (!StatementInspector.class.isAssignableFrom(type)) {
                return null;
            }
            return (StatementInspector) type.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            log.warn("Flow: could not instantiate existing Hibernate "
                    + "statement inspector {}: {}", existing, t.toString());
            return null;
        }
    }
}
