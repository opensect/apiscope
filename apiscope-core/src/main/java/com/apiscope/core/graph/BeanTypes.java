package com.apiscope.core.graph;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Defensive type inspection for the bean graph: proxy unwrapping,
 * framework-package detection and layer classification.
 *
 * <p>Everything is name-based — no Spring AOP, Spring Data or JPA type
 * is imported — and every step tolerates hostile or half-initialised
 * classes (missing optional dependencies, proxies whose target class
 * cannot be loaded) by degrading to a plain answer instead of throwing
 * into the host app.</p>
 */
final class BeanTypes {

    static final String CONTROLLER = "controller";
    static final String SERVICE = "service";
    static final String REPOSITORY = "repository";
    static final String COMPONENT = "component";
    static final String OTHER = "other";

    /** Packages that are never application beans. */
    private static final List<String> FRAMEWORK_PREFIXES = List.of(
            "org.springframework.", "org.hibernate.", "com.fasterxml.",
            "io.micrometer.", "org.apache.", "jakarta.", "java.",
            "javax.", "jdk.", "sun.", "com.sun.", "com.zaxxer.", "feign.",
            "ch.qos.", "org.slf4j.", "io.netty.", "reactor.",
            // APIScope's own library packages — but not com.apiscope.*
            // generally: the sample app (and any host app that happens to
            // live under com.apiscope) must still show its beans.
            "com.apiscope.core.", "com.apiscope.flow.",
            "com.apiscope.autoconfigure.");

    private BeanTypes() {}

    static boolean isFramework(Class<?> type) {
        if (type == null) return true;
        return isFrameworkName(type.getName());
    }

    static boolean isFrameworkName(String className) {
        if (className == null) return true;
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Unwraps proxies to the type a human would recognise: a CGLIB proxy
     * ({@code Foo$$SpringCGLIB$$0}) becomes its superclass, a JDK dynamic
     * proxy becomes its first non-framework interface (typically the
     * repository/service interface). Anything else is returned as-is.
     */
    static Class<?> unwrap(Class<?> type) {
        if (type == null) return null;
        try {
            Class<?> current = type;
            // CGLIB / ByteBuddy subclasses carry "$$" in the name.
            while (current.getName().contains("$$")
                    && current.getSuperclass() != null
                    && current.getSuperclass() != Object.class) {
                current = current.getSuperclass();
            }
            if (Proxy.isProxyClass(current)) {
                for (Class<?> iface : current.getInterfaces()) {
                    if (!isFramework(iface)) return iface;
                }
                // Only framework interfaces: keep the proxy class itself;
                // the framework check on its (jdk.proxy) name filters it.
                return current;
            }
            return current;
        } catch (Throwable ignored) {
            return type;
        }
    }

    /** Layer for a bean type: stereotype annotations first, package names as fallback. */
    static String layerOf(Class<?> type) {
        try {
            Set<String> annotations = annotationNames(type);
            if (annotations.contains("org.springframework.web.bind.annotation.RestController")
                    || annotations.contains("org.springframework.stereotype.Controller")) {
                return CONTROLLER;
            }
            if (annotations.contains("org.springframework.stereotype.Repository")
                    || extendsSpringDataRepository(type)) {
                return REPOSITORY;
            }
            if (annotations.contains("org.springframework.stereotype.Service")) {
                return SERVICE;
            }
            if (annotations.contains("org.springframework.stereotype.Component")
                    || annotations.contains("org.springframework.context.annotation.Configuration")
                    || annotations.contains("jakarta.annotation.ManagedBean")
                    || annotations.contains("jakarta.inject.Named")) {
                return COMPONENT;
            }
        } catch (Throwable ignored) {
            // Fall through to the package heuristic.
        }
        return layerFromPackage(type);
    }

    /** Truncation preference: controllers/repositories/services survive first. */
    static int layerPriority(String layer) {
        return switch (layer) {
            case CONTROLLER -> 0;
            case REPOSITORY -> 1;
            case SERVICE -> 2;
            case COMPONENT -> 3;
            default -> 4;
        };
    }

    private static String layerFromPackage(Class<?> type) {
        String pkg = type.getPackageName();
        if (pkg == null) return OTHER;
        for (String segment : pkg.split("\\.")) {
            switch (segment) {
                case "controller", "controllers", "web", "rest", "api" -> {
                    // "api"/"web" alone are weak signals; only trust the
                    // explicit controller segments plus a name suffix.
                    if (segment.startsWith("controller")
                            || type.getSimpleName().endsWith("Controller")) {
                        return CONTROLLER;
                    }
                }
                case "repository", "repositories", "dao", "persistence" -> {
                    if (segment.startsWith("repositor") || segment.equals("dao")
                            || type.getSimpleName().endsWith("Repository")) {
                        return REPOSITORY;
                    }
                }
                case "service", "services" -> {
                    return SERVICE;
                }
                default -> { /* keep scanning */ }
            }
        }
        if (type.getSimpleName().endsWith("Controller")) return CONTROLLER;
        if (type.getSimpleName().endsWith("Repository")) return REPOSITORY;
        if (type.getSimpleName().endsWith("Service")
                || type.getSimpleName().endsWith("ServiceImpl")) return SERVICE;
        return OTHER;
    }

    /** Whether any interface in the hierarchy is Spring Data's Repository. */
    static boolean extendsSpringDataRepository(Class<?> type) {
        Deque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        queue.add(type);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            if (current == null || !seen.add(current)) continue;
            try {
                for (Class<?> iface : current.getInterfaces()) {
                    String name = iface.getName();
                    if (name.equals("org.springframework.data.repository.Repository")
                            || (name.startsWith("org.springframework.data.")
                                    && name.contains(".repository."))) {
                        return true;
                    }
                    queue.add(iface);
                }
                if (current.getSuperclass() != null) queue.add(current.getSuperclass());
            } catch (Throwable ignored) {
                // Unloadable interface: skip this branch, keep going.
            }
        }
        return false;
    }

    /**
     * All annotation type names visible on a class, its superclasses and
     * interfaces, including meta-annotations (so a custom
     * {@code @MyService} meta-annotated with {@code @Service} counts).
     * Name-based only; never loads annotation classes by name.
     */
    static Set<String> annotationNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        Deque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        if (type != null) queue.add(type);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            if (current == null || current == Object.class || !seen.add(current)) continue;
            collectAnnotations(current, names, new HashSet<>(), 0);
            try {
                for (Class<?> iface : current.getInterfaces()) queue.add(iface);
                if (current.getSuperclass() != null) queue.add(current.getSuperclass());
            } catch (Throwable ignored) {
                // Skip unloadable hierarchy branches.
            }
        }
        return names;
    }

    /** Annotation type names on one element (field/method/parameter), with meta-annotations. */
    static Set<String> annotationNames(AnnotatedElement element) {
        Set<String> names = new HashSet<>();
        if (element != null) collectAnnotations(element, names, new HashSet<>(), 0);
        return names;
    }

    private static void collectAnnotations(AnnotatedElement element, Set<String> names,
                                           Set<String> visitedMeta, int depth) {
        if (depth > 4) return;
        Annotation[] annotations;
        try {
            annotations = element.getDeclaredAnnotations();
        } catch (Throwable ignored) {
            return; // e.g. annotation class missing from the classpath
        }
        for (Annotation annotation : annotations) {
            try {
                Class<? extends Annotation> annotationType = annotation.annotationType();
                String name = annotationType.getName();
                names.add(name);
                if (!name.startsWith("java.lang.annotation.")
                        && visitedMeta.add(name)) {
                    collectAnnotations(annotationType, names, visitedMeta, depth + 1);
                }
            } catch (Throwable ignored) {
                // Skip annotations that cannot be inspected.
            }
        }
    }
}
