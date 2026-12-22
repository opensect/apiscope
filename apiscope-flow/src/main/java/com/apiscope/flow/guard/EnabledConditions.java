package com.apiscope.flow.guard;

import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.ConfigurationCondition.ConfigurationPhase;

/**
 * Master-switch conditions shared by the flow auto-configurations and by
 * the stereotype annotations on flow components, so
 * {@code apiscope.enabled=false} disables every flow feature even when a
 * host application component-scans {@code com.apiscope} (scanned copies
 * must never resurrect a disabled feature). Each feature keeps its own
 * opt-in on top of the master switch, consistent with the core module.
 */
public final class EnabledConditions {

    private EnabledConditions() {}

    /** {@code apiscope.enabled} (default on) AND {@code apiscope.flow.enabled=true}. */
    public static class FlowEnabled extends AllNestedConditions {
        public FlowEnabled() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class ApiScopeEnabled {}

        @ConditionalOnProperty(prefix = "apiscope.flow", name = "enabled",
                havingValue = "true", matchIfMissing = false)
        static class FlowOptedIn {}
    }

    /** {@code apiscope.enabled} (default on) AND {@code apiscope.tracing.enabled=true}. */
    public static class TracingEnabled extends AllNestedConditions {
        public TracingEnabled() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class ApiScopeEnabled {}

        @ConditionalOnProperty(prefix = "apiscope.tracing", name = "enabled",
                havingValue = "true", matchIfMissing = false)
        static class TracingOptedIn {}
    }

    /**
     * {@code apiscope.enabled} (default on) AND (flow OR tracing on):
     * shared infrastructure such as the Hibernate statement inspector,
     * which both features need for SQL capture (M12).
     */
    public static class FlowOrTracingEnabled extends AllNestedConditions {
        public FlowOrTracingEnabled() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class ApiScopeEnabled {}

        static class FlowOrTracing extends AnyNestedCondition {
            FlowOrTracing() {
                super(ConfigurationPhase.PARSE_CONFIGURATION);
            }

            @ConditionalOnProperty(prefix = "apiscope.flow", name = "enabled",
                    havingValue = "true", matchIfMissing = false)
            static class FlowOptedIn {}

            @ConditionalOnProperty(prefix = "apiscope.tracing", name = "enabled",
                    havingValue = "true", matchIfMissing = false)
            static class TracingOptedIn {}
        }
    }

    /**
     * {@code apiscope.enabled} (default on) AND tracing on AND
     * {@code apiscope.graph.enabled} (default on): the graph aggregates
     * the span store, so it cannot exist without tracing.
     */
    public static class GraphEnabled extends AllNestedConditions {
        public GraphEnabled() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class ApiScopeEnabled {}

        @ConditionalOnProperty(prefix = "apiscope.tracing", name = "enabled",
                havingValue = "true", matchIfMissing = false)
        static class TracingOptedIn {}

        @ConditionalOnProperty(prefix = "apiscope.graph", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class GraphOptedIn {}
    }
}
