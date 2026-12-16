package com.apiscope.flow.guard;

import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Flow-module equivalent of the core authenticated-user detector (no core
 * dependency here, so the small reflective logic is duplicated). Detects an
 * authenticated Spring Security user reflectively — no compile-time or
 * runtime dependency on Spring Security; absent Spring Security or nobody
 * logged in simply reports {@code false}.
 *
 * <p>Anonymous authentication never counts: an
 * {@code AnonymousAuthenticationToken}, the {@code anonymousUser} principal,
 * or a {@code ROLE_ANONYMOUS} authority all report {@code false}, as does
 * every reflective failure (fail closed). The supplier is injectable for
 * tests with fake fixtures.</p>
 */
public class FlowAuthenticatedUserDetector {

    static final String SECURITY_CONTEXT_HOLDER_CLASS =
            "org.springframework.security.core.context.SecurityContextHolder";
    static final String ANONYMOUS_TOKEN_CLASS =
            "org.springframework.security.authentication.AnonymousAuthenticationToken";
    private static final String ANONYMOUS_PRINCIPAL = "anonymousUser";
    private static final String ANONYMOUS_AUTHORITY = "ROLE_ANONYMOUS";

    private final Supplier<Object> authenticationSupplier;
    private final String anonymousTokenClassName;

    public FlowAuthenticatedUserDetector(Supplier<Object> authenticationSupplier) {
        this(authenticationSupplier, ANONYMOUS_TOKEN_CLASS);
    }

    /** Seam for tests: fake anonymous-token fixtures use their own class name. */
    public FlowAuthenticatedUserDetector(Supplier<Object> authenticationSupplier,
                                         String anonymousTokenClassName) {
        this.authenticationSupplier = authenticationSupplier;
        this.anonymousTokenClassName = anonymousTokenClassName;
    }

    public static FlowAuthenticatedUserDetector springSecurity() {
        return new FlowAuthenticatedUserDetector(
                FlowAuthenticatedUserDetector::currentAuthentication);
    }

    public boolean isAuthenticatedUser() {
        try {
            return isAuthenticated(authenticationSupplier.get());
        } catch (RuntimeException e) {
            return false;
        }
    }

    boolean isAuthenticated(Object authentication) {
        if (authentication == null) return false;
        if (anonymousTokenClassName != null
                && anonymousTokenClassName.equals(authentication.getClass().getName())) {
            return false;
        }
        if (!Boolean.TRUE.equals(invoke(authentication, "isAuthenticated"))) {
            return false;
        }
        Object principal = invoke(authentication, "getPrincipal");
        if (principal == null || ANONYMOUS_PRINCIPAL.equals(principal)) return false;
        Object authorities = invoke(authentication, "getAuthorities");
        if (authorities instanceof Iterable<?> iterable) {
            for (Object authority : iterable) {
                if (ANONYMOUS_AUTHORITY.equals(authorityName(authority))) return false;
            }
        }
        return true;
    }

    private static String authorityName(Object authority) {
        if (authority == null) return null;
        if (authority instanceof String name) return name;
        Object name = invoke(authority, "getAuthority");
        return name instanceof String text ? text : null;
    }

    private static Object currentAuthentication() {
        try {
            Class<?> holder = Class.forName(SECURITY_CONTEXT_HOLDER_CLASS);
            Object context = invokeStatic(holder, "getContext");
            return context == null ? null : invoke(context, "getAuthentication");
        } catch (Throwable e) {
            return null;
        }
    }

    private static Object invoke(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable e) {
            return null;
        }
    }

    private static Object invokeStatic(Class<?> type, String methodName) {
        try {
            Method method = type.getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(null);
        } catch (Throwable e) {
            return null;
        }
    }
}
