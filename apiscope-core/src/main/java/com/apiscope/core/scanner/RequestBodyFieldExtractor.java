package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads request-body field metadata (name + type, nested for DTOs) from a
 * {@code @RequestBody} parameter type by reflection, for the API Testing
 * form and mock-data generation.
 *
 * <p>Best-effort and never fatal: JDK types, maps, collections of scalars,
 * enums and anything unreadable simply yield no fields, and any reflection
 * failure is swallowed so scanning can never break the host app. Cycles are
 * cut by tracking the classes on the current path, nesting is depth-limited,
 * and the field count per level is capped. Jackson {@code @JsonProperty}
 * names and {@code @JsonIgnore} are honoured reflectively, so there is no
 * compile dependency on Jackson annotations.</p>
 */
final class RequestBodyFieldExtractor {

    private static final Logger log = LoggerFactory.getLogger(RequestBodyFieldExtractor.class);

    static final int MAX_DEPTH = 3;
    static final int MAX_FIELDS_PER_LEVEL = 50;

    private RequestBodyFieldExtractor() {}

    /** Top-level DTO field cache: monoliths reuse DTOs across many endpoints. */
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, List<RequestBodyField>>
            CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** Fields of the given body type, or empty when it has no readable DTO fields. */
    static List<RequestBodyField> extract(Type bodyType) {
        try {
            Class<?> dto = dtoClass(bodyType);
            if (dto == null) return List.of();
            return CACHE.computeIfAbsent(dto,
                    type -> fieldsOf(type, 1, new HashSet<>(Set.of(type))));
        } catch (Throwable t) {
            log.debug("[APIScope] Could not read request-body fields for {}: {}",
                    bodyType, t.toString());
            return List.of();
        }
    }

    /** The DTO class behind a body type, or null for non-DTO bodies (Map, String, …). */
    private static Class<?> dtoClass(Type type) {
        Class<?> raw = rawClass(type);
        if (raw == null || !isDto(raw)) return null;
        return raw;
    }

    private static List<RequestBodyField> fieldsOf(Class<?> dto, int depth, Set<Class<?>> path) {
        List<RequestBodyField> fields = new ArrayList<>();
        if (dto.isRecord()) {
            for (RecordComponent component : dto.getRecordComponents()) {
                if (fields.size() >= MAX_FIELDS_PER_LEVEL) break;
                Annotation[] annotations = recordComponentAnnotations(dto, component);
                if (isIgnored(annotations)) continue;
                fields.add(toField(jsonName(annotations, component.getName()),
                        component.getGenericType(), depth, path, annotations));
            }
            return List.copyOf(fields);
        }
        for (Class<?> current = dto; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (fields.size() >= MAX_FIELDS_PER_LEVEL) return List.copyOf(fields);
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)
                        || field.isSynthetic() || isIgnored(field.getAnnotations())) {
                    continue;
                }
                fields.add(toField(jsonName(field.getAnnotations(), field.getName()),
                        field.getGenericType(), depth, path, field.getAnnotations()));
            }
        }
        return List.copyOf(fields);
    }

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
    private static Annotation[] recordComponentAnnotations(Class<?> dto,
                                                           RecordComponent component) {
        Map<Class<? extends Annotation>, Annotation> byType = new java.util.LinkedHashMap<>();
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

    private static RequestBodyField toField(String name, Type type, int depth, Set<Class<?>> path,
                                            Annotation[] annotations) {
        List<RequestBodyField> nested = List.of();
        Class<?> nestedDto = depth < MAX_DEPTH ? nestedDtoClass(type) : null;
        if (nestedDto != null && !path.contains(nestedDto)) {
            Set<Class<?>> childPath = new HashSet<>(path);
            childPath.add(nestedDto);
            nested = fieldsOf(nestedDto, depth + 1, childPath);
        }
        List<String> constraints = constraintsOf(annotations);
        boolean required = constraints.stream().anyMatch(c ->
                c.startsWith("NotNull") || c.startsWith("NotBlank") || c.startsWith("NotEmpty"));
        return new RequestBodyField(name, renderType(type), nested, required, constraints);
    }

    /**
     * Validation annotations in plain text, read reflectively by name so
     * there is no compile dependency on a validation provider. Covers
     * jakarta/javax validation and common Hibernate Validator constraints.
     */
    private static List<String> constraintsOf(Annotation[] annotations) {
        List<String> constraints = new java.util.ArrayList<>();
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

    /** DTO class for a field type, unwrapping Optional and collections of DTOs. */
    private static Class<?> nestedDtoClass(Type type) {
        Class<?> raw = rawClass(type);
        if (raw == null) return null;
        if (raw == Optional.class || Collection.class.isAssignableFrom(raw) || raw.isArray()) {
            return dtoClass(elementType(type));
        }
        return isDto(raw) ? raw : null;
    }

    private static Type elementType(Type type) {
        if (type instanceof ParameterizedType pt && pt.getActualTypeArguments().length > 0) {
            return pt.getActualTypeArguments()[0];
        }
        Class<?> raw = rawClass(type);
        return raw != null && raw.isArray() ? raw.getComponentType() : null;
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> clazz) return clazz;
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> clazz) {
            return clazz;
        }
        return null;
    }

    /** Application DTOs only: not JDK types, primitives, enums, maps or collections. */
    private static boolean isDto(Class<?> type) {
        if (type.isPrimitive() || type.isEnum() || type.isArray() || type.isInterface()) return false;
        if (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type)) return false;
        String pkg = type.getPackageName();
        return !pkg.startsWith("java.") && !pkg.startsWith("javax.") && !pkg.startsWith("jakarta.")
                && !pkg.startsWith("org.springframework.");
    }

    private static boolean isIgnored(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            if (annotation.annotationType().getName()
                    .equals("com.fasterxml.jackson.annotation.JsonIgnore")) {
                return true;
            }
        }
        return false;
    }

    /** {@code @JsonProperty("wire_name")} wins over the Java field name. */
    private static String jsonName(Annotation[] annotations, String fallback) {
        for (Annotation annotation : annotations) {
            if (annotation.annotationType().getName()
                    .equals("com.fasterxml.jackson.annotation.JsonProperty")) {
                try {
                    Object value = annotation.annotationType().getMethod("value").invoke(annotation);
                    if (value instanceof String name && !name.isBlank()) return name;
                } catch (ReflectiveOperationException ignored) {
                    // Fall through to the Java name.
                }
            }
        }
        return fallback;
    }

    /** Simple type rendering, e.g. {@code List<Item>}, {@code String[]}. */
    static String renderType(Type type) {
        if (type == null) return "Object";
        Class<?> raw = rawClass(type);
        if (raw == null) return type.getTypeName();
        if (raw.isArray()) return renderType(raw.getComponentType()) + "[]";
        if (type instanceof ParameterizedType pt && pt.getActualTypeArguments().length > 0) {
            StringBuilder out = new StringBuilder(raw.getSimpleName()).append('<');
            Type[] args = pt.getActualTypeArguments();
            for (int i = 0; i < args.length; i++) {
                if (i > 0) out.append(", ");
                out.append(renderType(args[i]));
            }
            return out.append('>').toString();
        }
        return raw.getSimpleName();
    }
}
