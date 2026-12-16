package com.apiscope.flow.tracing;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Thread-local stack of in-flight trace contexts. The server filter pushes
 * the request context; client interceptors and the method aspect read the
 * current context to parent their spans and propagate {@code traceparent}.
 */
public final class TraceContextHolder {

    private static final ThreadLocal<Deque<TraceContext>> STACK = new ThreadLocal<>();

    private TraceContextHolder() {}

    public static void push(TraceContext context) {
        Deque<TraceContext> stack = STACK.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            STACK.set(stack);
        }
        stack.push(context);
    }

    public static void pop() {
        Deque<TraceContext> stack = STACK.get();
        if (stack == null) return;
        if (!stack.isEmpty()) stack.pop();
        if (stack.isEmpty()) STACK.remove();
    }

    public static TraceContext current() {
        Deque<TraceContext> stack = STACK.get();
        return stack == null ? null : stack.peek();
    }

    public static void clear() {
        STACK.remove();
    }
}
