package com.apiscope.core.scanner;

import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads endpoint-level annotation metadata reflectively/by name, so there
 * is no compile dependency on Spring Security or OpenAPI: deprecated
 * markers, security annotations ({@code @PreAuthorize}, {@code @Secured},
 * {@code @RolesAllowed} → {@code authRequired}), and consumes/produces
 * media types from the mapping info (which already reflects composed /
 * meta-annotations and inherited mappings).
 */
final class EndpointAnnotationReader {

    private static final List<String> SECURITY_ANNOTATIONS = List.of(
            "org.springframework.security.access.prepost.PreAuthorize",
            "org.springframework.security.access.annotation.Secured",
            "jakarta.annotation.security.RolesAllowed",
            "javax.annotation.security.RolesAllowed");

    private EndpointAnnotationReader() {}

    static boolean isDeprecated(HandlerMethod hm) {
        if (hasAnnotation(hm, Deprecated.class.getName())) return true;
        // OpenAPI @Operation(deprecated = true), read reflectively.
        for (Annotation annotation : allAnnotations(hm)) {
            if (annotation.annotationType().getName()
                    .equals("io.swagger.v3.oas.annotations.Operation")) {
                try {
                    Object value = annotation.annotationType()
                            .getMethod("deprecated").invoke(annotation);
                    if (Boolean.TRUE.equals(value)) return true;
                } catch (ReflectiveOperationException ignored) {
                    // Older/newer OpenAPI annotation shape; ignore.
                }
            }
        }
        return false;
    }

    static boolean isAuthRequired(HandlerMethod hm) {
        return SECURITY_ANNOTATIONS.stream().anyMatch(name -> hasAnnotation(hm, name));
    }

    static List<String> consumes(RequestMappingInfo info) {
        try {
            return info.getConsumesCondition().getConsumableMediaTypes().stream()
                    .map(Object::toString).sorted().toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    static List<String> produces(RequestMappingInfo info) {
        try {
            return info.getProducesCondition().getProducibleMediaTypes().stream()
                    .map(Object::toString).sorted().toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private static boolean hasAnnotation(HandlerMethod hm, String annotationName) {
        return allAnnotations(hm).stream()
                .anyMatch(a -> a.annotationType().getName().equals(annotationName));
    }

    /** Method + class + interface/base-class annotations. */
    private static List<Annotation> allAnnotations(HandlerMethod hm) {
        List<Annotation> annotations = new ArrayList<>();
        Method method = hm.getMethod();
        annotations.addAll(Arrays.asList(method.getAnnotations()));
        for (Class<?> type = hm.getBeanType(); type != null; type = type.getSuperclass()) {
            annotations.addAll(Arrays.asList(type.getAnnotations()));
            for (Class<?> iface : type.getInterfaces()) {
                annotations.addAll(Arrays.asList(iface.getAnnotations()));
                try {
                    Method declared = iface.getDeclaredMethod(
                            method.getName(), method.getParameterTypes());
                    annotations.addAll(Arrays.asList(declared.getAnnotations()));
                } catch (NoSuchMethodException ignored) {
                    // Method not declared on this interface.
                }
            }
        }
        return annotations;
    }
}
