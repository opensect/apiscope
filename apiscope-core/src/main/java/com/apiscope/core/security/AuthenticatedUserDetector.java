package com.apiscope.core.security;

import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Detects an authenticated Spring Security user <em>reflectively</em>, so the
 * core module needs no compile-time (or runtime) dependency on Spring
 * Security. When Spring Security is absent, or nobody is logged in, this
 * simply reports {@code false} and the other protection checks decide.
 *
 * <p>An authentication counts only when {@code isAuthenticated()} is true,
 * the principal is present and is not the anonymous principal, the token is
 * not an {@code AnonymousAuthenticationToken}, and no {@code ROLE_ANONYMOUS}
 * authority is present. Every reflective failure fails closed.</p>
 *
 * <p>The authentication supplier is injectable so the logic is testable with
 * fake fixtures and no Spring Security on the classpath.</p>
 */
public class AuthenticatedUserDetector {

    static final String SECURITY_CONTEXT_HOLDER_CLASS =
            "org.springframework.security.core.context.SecurityContextHolder";
    static final String ANONYMOUS_TOKEN_CLASS =
            "org.springframework.security.authentication.AnonymousAuthenticationToken";
    private static final String ANONYMOUS_PRINCIPAL = "anonymousUser";
    private static final String ANONYMOUS_AUTHORITY = "ROLE_ANONYMOUS";

    private final Supplier<Object> authenticationSupplier;
    private final String anonymousTokenClassName;

    public AuthenticatedUserDetector(Supplier<Object> authenticationSupplier) {
        this(authenticationSupplier, ANONYMOUS_TOKEN_CLASS);
    }

    /** Seam for tests: fake anonymous-token fixtures use their own class name. */
    public AuthenticatedUserDetector(Supplier<Object> authenticationSupplier,
                                     String anonymousTokenClassName) {
        this.authenticationSupplier = authenticationSupplier;
        this.anonymousTokenClassName = anonymousTokenClassName;
    }

    /** Detector reading the current Spring Security authentication, if any. */
    public static AuthenticatedUserDetector springSecurity() {
        return new AuthenticatedUserDetector(
                AuthenticatedUserDetector::currentAuthentication);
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
            // Spring Security absent (the common case) or not initialised.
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
