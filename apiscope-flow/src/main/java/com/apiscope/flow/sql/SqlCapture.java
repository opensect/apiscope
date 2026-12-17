package com.apiscope.flow.sql;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Thread-local collector for SQL statements intercepted by {@link FlowStatementInspector}.
 *
 * <p>Usage pattern inside {@code FlowAspect}:
 * <pre>
 *   SqlCapture.begin();
 *   try {
 *       Object result = pjp.proceed();
 *       List&lt;String&gt; queries = SqlCapture.drain();
 *       ...
 *   } catch (Throwable ex) {
 *       SqlCapture.drain(); // ensure cleanup on any code path
 *       throw ex;
 *   }
 * </pre>
 *
 * <p>Capture sessions nest: intercepted methods routinely call other
 * intercepted methods on the same thread. Each {@link #begin()} therefore
 * records a mark (the current size of the shared statement list) on a stack
 * instead of replacing the list. {@link #drain()} pops one mark and returns
 * every statement recorded since that mark — including statements from nested
 * calls — without removing them, so an outer session still sees SQL issued
 * before, during and after an inner call. The thread-local state is dropped
 * only when the outermost session drains.
 *
 * <p>{@link #add} is a no-op when no capture session is active, so the
 * Hibernate interceptor never pays a cost outside of a traced request.
 *
 * <p>Bounds: at most {@link #MAX_STATEMENTS} statements of at most
 * {@link #MAX_STATEMENT_CHARS} chars each are retained per outermost
 * session (further statements are dropped, with one omission marker),
 * so a query-heavy request cannot grow the buffer — or the nested
 * {@link #drain()} copies — without limit.</p>
 */
public final class SqlCapture {

    /** Max statements retained per outermost capture session. */
    static final int MAX_STATEMENTS = 100;

    /** Max chars retained per statement (sanitized display caps lower). */
    static final int MAX_STATEMENT_CHARS = 2_000;

    static final String OMISSION_MARKER = "[further SQL statements omitted]";

    /** Shared statement list plus one size-mark per nested capture session. */
    private static final class CaptureState {
        final List<String> queries = new ArrayList<>();
        final Deque<Integer> marks = new ArrayDeque<>();
    }

    private static final ThreadLocal<CaptureState> STATE = new ThreadLocal<>();

    private SqlCapture() {}

    /** Start a (possibly nested) capture session for the current thread. */
    public static void begin() {
        CaptureState state = STATE.get();
        if (state == null) {
            state = new CaptureState();
            STATE.set(state);
        }
        state.marks.push(state.queries.size());
    }

    /**
     * Record one SQL statement. No-op when called outside an active capture session
     * (e.g. normal, non-traced requests).
     */
    public static void add(String sql) {
        if (sql == null) return;
        CaptureState state = STATE.get();
        if (state == null || state.marks.isEmpty()) return;
        if (state.queries.size() >= MAX_STATEMENTS) {
            if (state.queries.size() == MAX_STATEMENTS) {
                state.queries.add(OMISSION_MARKER);
            }
            return;
        }
        state.queries.add(sql.length() <= MAX_STATEMENT_CHARS
                ? sql : sql.substring(0, MAX_STATEMENT_CHARS));
    }

    /**
     * End the innermost capture session and return all SQL statements recorded
     * since its {@link #begin()}, including those from nested sessions.
     * Statements are retained for outer sessions; thread-local state is
     * cleared when the outermost session ends. Always safe to call; returns
     * an empty list when no session was started.
     */
    public static List<String> drain() {
        CaptureState state = STATE.get();
        if (state == null || state.marks.isEmpty()) {
            STATE.remove();
            return List.of();
        }
        int mark = state.marks.pop();
        // Defensive clamp: mark can never exceed the list size in normal use.
        int from = Math.min(mark, state.queries.size());
        List<String> result = List.copyOf(state.queries.subList(from, state.queries.size()));
        if (state.marks.isEmpty()) {
            STATE.remove();
        }
        return result;
    }

}
