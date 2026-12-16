package com.apiscope.flow.aspect;

import com.apiscope.flow.model.TraceEvent;
import com.apiscope.flow.serializer.TraceSerializer;
import com.apiscope.flow.spi.TraceEventSink;
import com.apiscope.flow.sql.SqlCapture;
import com.apiscope.flow.tracing.TraceContext;
import com.apiscope.flow.tracing.TraceContextHolder;
import com.apiscope.flow.tracing.TraceParent;
import com.apiscope.flow.tracing.TracingService;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Spring AOP aspect that intercepts public method calls on {@code @Service},
 * {@code @RestController}, and {@code @Repository} beans belonging to the host application
 * during a traced HTTP request.
 *
 * <p>A request is considered "traced" only if the incoming HTTP request carries the header
 * {@code X-Flow-Trace-Id} naming a trace that is actually registered and still
 * active (see {@link TraceEventSink#isTraceActive}). Arbitrary header values
 * are ignored, so normal traffic — and forged headers — pass through with zero
 * overhead beyond a header/registry check and never allocate step counters.
 *
 * <p>The aspect skips any class inside {@code com.apiscope} to avoid recursively
 * tracing its own internals.
 *
 * <p>Input args and return values are serialized to JSON (capped at 2 KB).
 * Non-serializable types fall back to {@link Object#toString()}.
 *
 * <p>Isolation contract: tracing must never change host behaviour. Every
 * tracing step (metadata, serialization, SQL capture, event push) is guarded
 * against {@link Throwable}; a tracing failure is logged and the advised
 * method's original result — or original exception, rethrown unchanged — is
 * preserved exactly.
 */
@Aspect
@Component
public class FlowAspect {

    private static final Logger log = LoggerFactory.getLogger(FlowAspect.class);

    /** Header name injected by FlowExecutorService on outbound RestClient calls. */
    public static final String TRACE_HEADER = "X-Flow-Trace-Id";

    private final TraceEventSink  sink;
    private final TraceSerializer serializer;
    private final ObjectProvider<TracingService> tracingServiceProvider;

    /** Per-trace step counters so each step gets a unique ascending index. */
    private final Map<String, AtomicInteger> stepCounters = new ConcurrentHashMap<>();

    public FlowAspect(TraceEventSink sink, TraceSerializer serializer,
                      ObjectProvider<TracingService> tracingServiceProvider) {
        this.sink       = sink;
        this.serializer = serializer;
        this.tracingServiceProvider = tracingServiceProvider;
    }

    /**
     * Intercepts all public methods on @Service, @RestController, and @Repository beans,
     * excluding the flow/core/autoconfigure internals to prevent recursive self-tracing.
     */
    @Around("""
            (within(@org.springframework.stereotype.Service *)
             || within(@org.springframework.web.bind.annotation.RestController *)
             || within(@org.springframework.stereotype.Repository *))
            && !within(com.apiscope.flow..*)
            && !within(com.apiscope.core..*)
            && !within(com.apiscope.autoconfigure..*)
            """)
    public Object traceMethodCall(ProceedingJoinPoint pjp) throws Throwable {
        String traceId = resolveTraceId();
        boolean sseActive = traceId != null && isTraceActive(traceId);
        // Distributed tracing: a trace context on this thread (inbound
        // traceparent or flow execution) also records internal/db spans,
        // even when no live SSE trace is registered.
        TraceContext parentContext = TraceContextHolder.current();
        TracingService tracing = parentContext == null
                ? null : tracingServiceProvider.getIfAvailable();
        if (!sseActive && tracing == null) {
            return pjp.proceed();
        }
        if (!sseActive) {
            traceId = parentContext.traceId();
        }
        TraceContext spanContext = tracing == null ? null
                : parentContext.child(TraceParent.newSpanId());

        // ── Tracing metadata: every step isolated, safe defaults on failure ──
        String className  = safeClassName(pjp);
        String methodName = safeMethodName(pjp);
        String layer      = resolveLayer(safeTarget(pjp));
        int    stepIndex  = sseActive ? nextStep(traceId) : -1;
        String inputJson  = sseActive ? safeSerializeArgs(pjp) : null;

        boolean captureStarted = false;
        try {
            SqlCapture.begin();
            captureStarted = true;
        } catch (Throwable t) {
            logTracingFailure("SQL capture begin", t);
        }

        long start = System.currentTimeMillis();
        // Push so nested method calls parent to this span (and outbound
        // client spans parent correctly); popped on both paths below.
        if (spanContext != null) TraceContextHolder.push(spanContext);
        Object result;
        try {
            result = pjp.proceed();
        } catch (Throwable ex) {
            // Host exception: record the ERROR step (isolated), then rethrow
            // the original exception object unchanged.
            long durationMs = System.currentTimeMillis() - start;
            List<String> queries = drainQuietly(captureStarted);
            if (sseActive) {
                pushStepQuietly(traceId, new TraceEvent(
                        traceId, stepIndex, layer, className, methodName,
                        inputJson, null, durationMs, "ERROR", safeErrorMessage(ex), queries));
            }
            recordSpansQuietly(tracing, spanContext, className, methodName,
                    ex.getClass().getSimpleName(), queries, start);
            if (spanContext != null) TraceContextHolder.pop();
            throw ex;
        }

        long durationMs = System.currentTimeMillis() - start;
        List<String> queries = drainQuietly(captureStarted);
        if (sseActive) {
            pushStepQuietly(traceId, new TraceEvent(
                    traceId, stepIndex, layer, className, methodName,
                    inputJson, safeSerializeValue(result), durationMs, "EXIT", null, queries));
        }
        recordSpansQuietly(tracing, spanContext, className, methodName,
                null, queries, start);
        if (spanContext != null) TraceContextHolder.pop();
        return result;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Read the X-Flow-Trace-Id header from the current request thread.
     * Returns null for normal requests and for blank header values.
     */
    private String resolveTraceId() {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs == null) return null;
            HttpServletRequest request = attrs.getRequest();
            String traceId = request.getHeader(TRACE_HEADER);
            if (traceId == null || traceId.isBlank()) return null;
            return traceId.trim();
        } catch (Throwable t) {
            logTracingFailure("trace-id resolution", t);
            return null;
        }
    }

    /** Registered-and-active check; on any failure, do not trace. */
    private boolean isTraceActive(String traceId) {
        try {
            return sink.isTraceActive(traceId);
        } catch (Throwable t) {
            logTracingFailure("trace-active check", t);
            return false;
        }
    }

    private Object safeTarget(ProceedingJoinPoint pjp) {
        try {
            return pjp.getTarget();
        } catch (Throwable t) {
            logTracingFailure("target resolution", t);
            return null;
        }
    }

    private String safeClassName(ProceedingJoinPoint pjp) {
        try {
            Object target = pjp.getTarget();
            return target != null ? target.getClass().getSimpleName() : "Unknown";
        } catch (Throwable t) {
            logTracingFailure("class-name resolution", t);
            return "Unknown";
        }
    }

    private String safeMethodName(ProceedingJoinPoint pjp) {
        try {
            return ((MethodSignature) pjp.getSignature()).getName();
        } catch (Throwable t) {
            logTracingFailure("method-name resolution", t);
            return "unknown";
        }
    }

    private String safeSerializeArgs(ProceedingJoinPoint pjp) {
        try {
            return serializer.serializeArgs(pjp.getArgs());
        } catch (Throwable t) {
            logTracingFailure("args serialization", t);
            return "\"<unserializable>\"";
        }
    }

    private String safeSerializeValue(Object result) {
        try {
            return serializer.serializeValue(result);
        } catch (Throwable t) {
            logTracingFailure("result serialization", t);
            return "\"<unserializable>\"";
        }
    }

    private String safeErrorMessage(Throwable ex) {
        try {
            return serializer.buildErrorMessage(ex);
        } catch (Throwable t) {
            logTracingFailure("error-message build", t);
            return ex.getClass().getName();
        }
    }

    /**
     * Drain this level's SQL capture session. Only drains if this level
     * actually began a session, so a failed {@code begin()} can never pop an
     * outer session's mark.
     */
    private List<String> drainQuietly(boolean captureStarted) {
        if (!captureStarted) return List.of();
        try {
            return SqlCapture.drain();
        } catch (Throwable t) {
            logTracingFailure("SQL capture drain", t);
            return List.of();
        }
    }

    /** Internal method span + db spans for captured SQL; failure-isolated. */
    private void recordSpansQuietly(TracingService tracing, TraceContext spanContext,
                                    String className, String methodName, String errorType,
                                    List<String> queries, long startMs) {
        if (tracing == null || spanContext == null) return;
        try {
            long endMs = System.currentTimeMillis();
            tracing.recordInternalSpan(spanContext, className + "." + methodName,
                    errorType, startMs, endMs);
            // Db spans are recorded once by TracingFilter from the outer
            // SQL capture session, so nested method drains cannot duplicate
            // them. (queries is used for the SSE step above.)
        } catch (Throwable t) {
            logTracingFailure("span recording", t);
        }
    }

    private void pushStepQuietly(String traceId, TraceEvent event) {
        try {
            sink.pushStep(traceId, event);
        } catch (Throwable t) {
            logTracingFailure("step push", t);
        }
    }

    /**
     * Log a tracing failure without ever throwing. Fatal VM errors are logged
     * at error level rather than silently swallowed; the host method's result
     * or exception is still preserved, per the isolation contract.
     */
    private void logTracingFailure(String stage, Throwable t) {
        try {
            if (t instanceof VirtualMachineError || t instanceof ThreadDeath) {
                log.error("Flow tracing failed during {} with a fatal error; "
                        + "host method behaviour preserved", stage, t);
            } else {
                log.debug("Flow tracing failed during {}: {}", stage, t.toString());
            }
        } catch (Throwable ignored) {
            // Even logging must not break the host method.
        }
    }

    /**
     * Determine the layer label from the bean's stereotype annotations.
     * Uses merged-annotation lookup so meta-annotations (a custom stereotype
     * annotated with {@code @Service}, etc.) and annotations inherited from
     * superclasses/interfaces — including through CGLIB proxy subclasses —
     * are recognised, not just directly-present annotations.
     */
    private String resolveLayer(Object target) {
        if (target == null) return "COMPONENT";
        try {
            Class<?> cls = target.getClass();
            if (AnnotatedElementUtils.findMergedAnnotation(cls, RestController.class) != null) {
                return "CONTROLLER";
            }
            if (AnnotatedElementUtils.findMergedAnnotation(cls, Service.class) != null) {
                return "SERVICE";
            }
            if (AnnotatedElementUtils.findMergedAnnotation(cls, Repository.class) != null) {
                return "REPOSITORY";
            }
            return "COMPONENT";
        } catch (Throwable t) {
            logTracingFailure("layer resolution", t);
            return "COMPONENT";
        }
    }

    /** Get or create a step counter for the trace and return the next index. */
    private int nextStep(String traceId) {
        try {
            return stepCounters.computeIfAbsent(traceId, id -> new AtomicInteger(0))
                               .getAndIncrement();
        } catch (Throwable t) {
            logTracingFailure("step counter", t);
            return -1;
        }
    }

    /**
     * Returns the total number of steps recorded for the given trace and removes
     * the counter entry from the map (prevents unbounded memory growth).
     * Called by {@link com.apiscope.flow.executor.FlowExecutorService} before
     * pushing the {@code done} event, and again from its {@code finally} block
     * so failed traces are cleared too. Safe to call more than once.
     */
    public int getAndClearStepCount(String traceId) {
        if (traceId == null) return 0;
        AtomicInteger counter = stepCounters.remove(traceId);
        return counter != null ? counter.get() : 0;
    }
}
