package com.apiscope.flow.sql;

import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Hibernate {@link StatementInspector} that feeds every SQL statement into
 * {@link SqlCapture} so it can be associated with the current AOP-traced method.
 *
 * <p>This bean is registered with Hibernate via
 * {@code hibernate.session_factory.statement_inspector} only when
 * {@code hibernate-core} is present on the classpath (guarded by
 * {@code @ConditionalOnClass} in the auto-configuration).
 *
 * <p>If the host application already had a statement inspector (SQL rewriting
 * for tenancy, auditing, …), it is passed as {@code delegate}: the delegate
 * runs first, its result is what gets captured and returned to Hibernate, so
 * host behaviour is preserved exactly. A delegate exception propagates
 * unchanged, exactly as it would without Flow installed.
 *
 * <p>When no Flow-Tracer capture session is active (i.e. a normal, non-traced
 * request), {@link SqlCapture#add} is a no-op, so there is zero overhead on
 * production traffic beyond the delegate call the host already paid for.
 */
public class FlowStatementInspector implements StatementInspector {

    private static final Logger log = LoggerFactory.getLogger(FlowStatementInspector.class);

    private final StatementInspector delegate;

    public FlowStatementInspector() {
        this(null);
    }

    public FlowStatementInspector(StatementInspector delegate) {
        this.delegate = delegate;
    }

    @Override
    public String inspect(String sql) {
        String result = delegate != null ? delegate.inspect(sql) : sql;
        try {
            SqlCapture.add(result);
        } catch (Throwable t) {
            // Capture is tracing only; it must never break statement execution.
            log.debug("Flow SQL capture failed: {}", t.toString());
        }
        return result;
    }
}
