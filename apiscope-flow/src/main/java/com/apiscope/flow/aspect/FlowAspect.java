package com.apiscope.flow.aspect;

import com.apiscope.flow.model.TraceEvent;
import com.apiscope.flow.serializer.TraceSerializer;
import com.apiscope.flow.spi.TraceEventSink;
import com.apiscope.flow.sql.SqlCapture;
import com.apiscope.flow.tracing.TraceContext;
import com.apiscope.flow.tracing.TraceContextHolder;
import com.apiscope.flow.tracing.TraceParent;
import com.apiscope.flow.tracing.SqlSanitizer;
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
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Spring AOP aspect that intercepts public method calls on {@code @Service},
 * {@code @RestController}, {@code @Controller}, and {@code @Repository} beans
 * belonging to the host application during a traced HTTP request.
 * Plain {@code @Component} beans are deliberately not advised: that
 * would trace infrastructure components too. ({@code resolveLayer}
 * still labels such a bean {@code COMPONENT} if it is ever reached
 * through a meta-annotation.) {@code Object} methods
 * ({@code toString}/{@code hashCode}/{@code equals}/…) never become
 * steps.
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
public class FlowAspect {

    private static final Logger log = LoggerFactory.getLogger(FlowAspect.class);

    /** Header name injected by FlowExecutorService on outbound RestClient calls. */
    public static final String TRACE_HEADER = "X-Flow-Trace-Id";

    private final TraceEventSink  sink;
    private final TraceSerializer serializer;
    private final ObjectProvider<TracingService> tracingServiceProvider;

    /** Per-trace step counters so each step gets a unique ascending index. */
    private final Map<String, StepCounter> stepCounters = new ConcurrentHashMap<>();

    /** Layer label per bean class; annotation lookups are not per-call. */
    private final Map<Class<?>, String> layerCache = new ConcurrentHashMap<>();

    /** Step counters older than this are swept (leak backstop). */
    private static final long STEP_COUNTER_TTL_MS = 300_000L;
    private final AtomicLong lastCounterSweepMs = new AtomicLong(0L);

    private record StepCounter(AtomicInteger count, long createdAtMs,
                               AtomicBoolean closed) {
        StepCounter() {
            this(new AtomicInteger(0), System.currentTimeMillis(),
                    new AtomicBoolean(false));
        }
    }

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
             || within(@org.springframework.stereotype.Controller *)
             || within(@org.springframework.stereotype.Repository *))
            && !within(com.apiscope.flow..*)
            && !within(com.apiscope.core..*)
            && !within(com.apiscope.autoconfigure..*)
            """)
    public Object traceMethodCall(ProceedingJoinPoint pjp) throws Throwable {
        if (isObjectMethod(pjp)) {
            return pjp.proceed();
        }
        String traceId = resolveTraceId();
        boolean sseActive = traceId != null && isTraceActive(traceId);
        // Distributed tracing: a trace context on this thread (inbound
        // traceparent or flow execution) also records internal/db spans,
        // even when no live SSE trace is registered.
        TraceContext parentContext = TraceContextHolder.current();
        TracingService tracing = parentContext == null
                ? null : tracingServiceProvider.getIfAvailable();
        // H3: an unsampled trace with no live SSE stream records
        // nothing — skip aspect/SQL capture work entirely. (With SSE
        // live, steps are still captured for the UI; span recording
        // itself drops unsampled spans.)
        if (!sseActive && (tracing == null || !parentContext.sampled())) {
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

        // M4: SQL is drained/sanitised here only for SSE step payloads.
        // Tracing-only db spans come from the filter's outer capture
        // session, so no per-method session is needed then.
        boolean captureStarted = false;
        if (sseActive) {
            try {
                SqlCapture.begin();
                captureStarted = true;
            } catch (Throwable t) {
                logTracingFailure("SQL capture begin", t);
            }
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
                    ex.getClass().getSimpleName(), start);
            if (spanContext != null) TraceContextHolder.pop();
            throw ex;
        }

        long durationMs = System.currentTimeMillis() - start;
        List<String> queries = drainQuietly(captureStarted);
        if (sseActive) {
            pushStepQuietly(traceId, new TraceEvent(
                    traceId, stepIndex, layer, className, methodName,
                    inputJson, safeSerializeValue(result, methodName),
                    durationMs, "EXIT", null, queries));
        }
        recordSpansQuietly(tracing, spanContext, className, methodName,
                null, start);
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
            String[] paramNames = null;
            try {
                paramNames = ((MethodSignature) pjp.getSignature())
                        .getParameterNames();
            } catch (Throwable ignored) {
                // Names unavailable: field-level redaction still applies.
            }
            return serializer.serializeArgs(pjp.getArgs(), paramNames);
        } catch (Throwable t) {
            logTracingFailure("args serialization", t);
            return "\"<unserializable>\"";
        }
    }

    private String safeSerializeValue(Object result, String methodName) {
        try {
            return serializer.serializeValue(result, methodName);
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
            // Step payloads carry sanitized SQL only — literals (which
            // can hold personal data/secrets) never reach the UI.
            return SqlCapture.drain().stream()
                    .map(SqlSanitizer::sanitize)
                    .toList();
        } catch (Throwable t) {
            logTracingFailure("SQL capture drain", t);
            return List.of();
        }
    }

    /** Internal method span + db spans for captured SQL; failure-isolated. */
    private void recordSpansQuietly(TracingService tracing, TraceContext spanContext,
                                    String className, String methodName, String errorType,
                                    long startMs) {
        if (tracing == null || spanContext == null) return;
        try {
            long endMs = System.currentTimeMillis();
            tracing.recordInternalSpan(spanContext, className + "." + methodName,
                    errorType, startMs, endMs);
            // Db spans are recorded once by TracingFilter from the outer
            // SQL capture session, so nested method drains cannot duplicate
            // them.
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
            return layerCache.computeIfAbsent(target.getClass(), cls -> {
                if (AnnotatedElementUtils.findMergedAnnotation(cls, RestController.class) != null
                        || AnnotatedElementUtils.findMergedAnnotation(cls, Controller.class) != null) {
                    return "CONTROLLER";
                }
                if (AnnotatedElementUtils.findMergedAnnotation(cls, Service.class) != null) {
                    return "SERVICE";
                }
                if (AnnotatedElementUtils.findMergedAnnotation(cls, Repository.class) != null) {
                    return "REPOSITORY";
                }
                return "COMPONENT";
            });
        } catch (Throwable t) {
            logTracingFailure("layer resolution", t);
            return "COMPONENT";
        }
    }

    /** {@code Object} methods (toString/hashCode/equals/…) are never steps. */
    private boolean isObjectMethod(ProceedingJoinPoint pjp) {
        try {
            return ((MethodSignature) pjp.getSignature()).getMethod()
                    .getDeclaringClass() == Object.class;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Get or create a step counter for the trace and return the next
     * index. Create-and-check is atomic ({@code compute}): a counter
     * the executor already closed is replaced rather than resurrected,
     * and the TTL sweep bounds any entry created after the executor's
     * final clear (async host threads) so counters cannot leak.
     */
    private int nextStep(String traceId) {
        try {
            sweepStepCounters();
            StepCounter counter = stepCounters.compute(traceId,
                    (id, existing) -> existing == null || existing.closed().get()
                            ? new StepCounter() : existing);
            return counter.count().getAndIncrement();
        } catch (Throwable t) {
            logTracingFailure("step counter", t);
            return -1;
        }
    }

    /** Throttled eviction of step counters past their TTL. */
    private void sweepStepCounters() {
        long now = System.currentTimeMillis();
        long last = lastCounterSweepMs.get();
        if (now - last < 60_000L) return;
        if (!lastCounterSweepMs.compareAndSet(last, now)) return;
        stepCounters.entrySet().removeIf(entry ->
                now - entry.getValue().createdAtMs() > STEP_COUNTER_TTL_MS);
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
        sweepStepCounters();
        StepCounter counter = stepCounters.remove(traceId);
        if (counter == null) return 0;
        counter.closed().set(true);
        return counter.count().get();
    }
}
