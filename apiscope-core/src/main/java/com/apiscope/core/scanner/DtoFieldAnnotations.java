package com.apiscope.core.scanner;

import java.lang.annotation.Annotation;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Annotation reading for DTO fields: Jackson {@code @JsonProperty} names
 * and {@code required} flags, {@code @JsonIgnore}, and validation
 * constraints in plain text — all read reflectively by annotation name, so
 * there is no compile dependency on Jackson or a validation provider.
 */
final class DtoFieldAnnotations {

    private DtoFieldAnnotations() {}

    /**
     * Annotations declared on a record component, merged from every element
     * they propagate to. Validation/Jackson annotations do not target
     * {@code RECORD_COMPONENT}, so {@code record Dto(@NotBlank String name)}
     * puts {@code @NotBlank} on the field, accessor and constructor
     * parameter — never on the {@link RecordComponent} itself. Reading only
     * the component would silently drop every constraint, {@code @JsonProperty}
     * name and {@code @JsonIgnore} on record DTOs. First occurrence per
     * annotation type wins, so propagation duplicates collapse to one.
     */
    static Annotation[] mergedRecordComponent(Class<?> dto, RecordComponent component) {
        Map<Class<? extends Annotation>, Annotation> byType = new LinkedHashMap<>();
        for (Annotation annotation : component.getAnnotations()) {
            byType.putIfAbsent(annotation.annotationType(), annotation);
        }
        try {
            for (Annotation annotation
                    : dto.getDeclaredField(component.getName()).getAnnotations()) {
                byType.putIfAbsent(annotation.annotationType(), annotation);
            }
        } catch (NoSuchFieldException ignored) {
            // Component/accessor annotations still apply.
        }
        for (Annotation annotation : component.getAccessor().getAnnotations()) {
            byType.putIfAbsent(annotation.annotationType(), annotation);
        }
        return byType.values().toArray(Annotation[]::new);
    }

    /**
     * Validation annotations in plain text, read reflectively by name so
     * there is no compile dependency on a validation provider. Covers
     * jakarta/javax validation and common Hibernate Validator constraints.
     */
    static List<String> constraintsOf(Annotation[] annotations) {
        List<String> constraints = new ArrayList<>();
        for (Annotation annotation : annotations) {
            String type = annotation.annotationType().getName();
            if (!type.startsWith("jakarta.validation.constraints.")
                    && !type.startsWith("javax.validation.constraints.")
                    && !type.startsWith("org.hibernate.validator.constraints.")) {
                continue;
            }
            String name = annotation.annotationType().getSimpleName();
            String detail = constraintDetail(annotation, name);
            constraints.add(detail.isEmpty() ? name : name + "(" + detail + ")");
        }
        return List.copyOf(constraints);
    }

    private static String constraintDetail(Annotation annotation, String name) {
        try {
            return switch (name) {
                case "Size", "Length" -> "min=" + attribute(annotation, "min")
                        + ", max=" + attribute(annotation, "max");
                case "Min", "Max", "DecimalMin", "DecimalMax" ->
                        "value=" + attribute(annotation, "value");
                case "Pattern" -> "regexp=" + attribute(annotation, "regexp");
                default -> "";
            };
        } catch (ReflectiveOperationException ex) {
            return "";
        }
    }

    private static Object attribute(Annotation annotation, String name)
            throws ReflectiveOperationException {
        return annotation.annotationType().getMethod(name).invoke(annotation);
    }

    static boolean isIgnored(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            if (annotation.annotationType().getName()
                    .equals("com.fasterxml.jackson.annotation.JsonIgnore")) {
                return true;
            }
        }
        return false;
    }

    /** {@code @JsonProperty("wire_name")} wins over the Java field name. */
    static String jsonName(Annotation[] annotations, String fallback) {
        String value = jsonPropertyAttribute(annotations, "value");
        return value != null && !value.isBlank() ? value : fallback;
    }

    static boolean jsonPropertyRequired(Annotation[] annotations) {
        return Boolean.TRUE.equals(jsonPropertyAttribute(annotations, "required"));
    }

    private static <T> T jsonPropertyAttribute(Annotation[] annotations, String attribute) {
        for (Annotation annotation : annotations) {
            if (annotation.annotationType().getName()
                    .equals("com.fasterxml.jackson.annotation.JsonProperty")) {
                try {
                    @SuppressWarnings("unchecked")
                    T value = (T) annotation.annotationType()
                            .getMethod(attribute).invoke(annotation);
                    return value;
                } catch (ReflectiveOperationException ignored) {
                    return null;
                }
            }
        }
        return null;
    }
}
