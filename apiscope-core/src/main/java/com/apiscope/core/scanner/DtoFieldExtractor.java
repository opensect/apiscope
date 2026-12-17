package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads DTO field metadata (name + type, nested for DTOs) from request-body
 * and response payload types by reflection, for the API Explorer, the API
 * Testing form, mock-data generation and the embedded endpoint documents.
 * One shared extractor serves both sides so request and response schemas
 * behave identically.
 *
 * <p><b>Unwrapping.</b> Transparent wrappers contribute their element type's
 * fields directly: {@code ResponseEntity<T>} / {@code HttpEntity<T>},
 * {@code Optional<T>}, Spring Data {@code Page<T>} / {@code Slice<T>}
 * (detected by type name through the supertype hierarchy, so there is no
 * compile dependency on Spring Data), collections and arrays of DTOs —
 * recursively, so {@code ResponseEntity<List<UserDto>>} yields the
 * {@code UserDto} fields. Any other application DTO is a wrapper in its own
 * right: {@code ApiResponse<UserDto>} yields the wrapper's fields with its
 * {@code T data} field resolved to {@code UserDto}, nested fields included.
 * Maps yield no fields (the map type itself is documented; no keys are
 * invented), as do {@code void}, {@code String}, primitives, enums and
 * other JDK/framework types.</p>
 *
 * <p><b>Limits.</b> Best-effort and never fatal: any reflection failure is
 * swallowed so scanning can never break the host app. Cycles are cut by
 * tracking the classes on the current path, nesting is depth-limited, and
 * the field count per level is capped. Type variables are resolved from
 * actual type arguments (including through generic superclasses and
 * supertype element types such as {@code class UserPage implements
 * Page<UserDto>}); a variable with no actual argument — a raw generic type
 * or an unbounded {@code <T>} handler — stays unresolved and yields no
 * nested fields. Only declared fields/record components are read:
 * getter-only computed properties and class-level
 * {@code @JsonIgnoreProperties} are not honoured. Jackson
 * {@code @JsonProperty} names (including {@code required = true}) and
 * {@code @JsonIgnore} are honoured reflectively, so there is no compile
 * dependency on Jackson annotations.</p>
 */
final class DtoFieldExtractor {

    private static final Logger log = LoggerFactory.getLogger(DtoFieldExtractor.class);

    static final int MAX_DEPTH = 3;
    static final int MAX_FIELDS_PER_LEVEL = 50;

    /**
     * Wrapper types whose payload is the element type, matched by name so
     * optional libraries (Spring Data) need no compile dependency. Spring
     * Data {@code Page}/{@code Slice} are interfaces; a host interface with
     * either simple name is treated the same way, while a host class/record
     * named {@code Page} is read as an ordinary DTO wrapper.
     */
    private static final Set<String> TRANSPARENT_WRAPPERS = Set.of(
            "org.springframework.http.ResponseEntity",
            "org.springframework.http.HttpEntity",
            "java.util.Optional",
            "org.springframework.data.domain.Page",
            "org.springframework.data.domain.Slice");

    private DtoFieldExtractor() {}

    /**
     * Top-level payload cache: monoliths reuse DTOs across many endpoints.
     * Bounded (access-order LRU) so a long-lived host app cannot grow it
     * without limit; keys are type signatures, values immutable.
     */
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Map<String, List<RequestBodyField>> CACHE =
            new LinkedHashMap<>(64, 0.75f, true);

    /** Fields of a {@code @RequestBody}-style payload type, or empty. */
    static List<RequestBodyField> extractRequestBody(Type bodyType) {
        return extractPayload(bodyType);
    }

    /** Fields of a handler return type, unwrapping as documented above. */
    static List<RequestBodyField> extractResponse(Type returnType) {
        return extractPayload(returnType);
    }

    private static List<RequestBodyField> extractPayload(Type payloadType) {
        if (payloadType == null) return List.of();
        try {
            String key = GenericTypes.typeKey(payloadType);
            synchronized (CACHE) {
                List<RequestBodyField> cached = CACHE.get(key);
                if (cached != null) return cached;
            }
            List<RequestBodyField> fields = fieldsForPayload(payloadType, 1, Set.of());
            synchronized (CACHE) {
                CACHE.put(key, fields);
                while (CACHE.size() > MAX_CACHE_ENTRIES) {
                    var iterator = CACHE.keySet().iterator();
                    iterator.next();
                    iterator.remove();
                }
            }
            return fields;
        } catch (Throwable t) {
            log.debug("[APIScope] Could not read DTO fields for {}: {}",
                    payloadType, t.toString());
            return List.of();
        }
    }

    /**
     * Fields of one payload type at the given nesting depth. Transparent
     * wrappers, collections and arrays recurse into their element type at
     * the same depth; a DTO contributes its own fields, with {@code path}
     * holding the DTO classes already being expanded on this branch.
     */
    private static List<RequestBodyField> fieldsForPayload(Type type, int depth,
                                                           Set<Class<?>> path) {
        if (type == null) return List.of();
        if (type instanceof WildcardType wildcard) {
            Type upper = wildcard.getUpperBounds()[0];
            return upper == Object.class ? List.of() : fieldsForPayload(upper, depth, path);
        }
        if (type instanceof TypeVariable<?> variable) {
            Type bound = variable.getBounds()[0];
            return bound == Object.class ? List.of() : fieldsForPayload(bound, depth, path);
        }
        if (type instanceof GenericArrayType array) {
            return fieldsForPayload(array.getGenericComponentType(), depth, path);
        }
        Class<?> raw = GenericTypes.rawClass(type);
        if (raw == null) return List.of();
        if (raw.isArray()) return fieldsForPayload(raw.getComponentType(), depth, path);

        Type element = elementType(type, raw);
        if (element != null) return fieldsForPayload(element, depth, path);
        if (!isDto(raw) || path.contains(raw)) return List.of();

        Set<Class<?>> childPath = new HashSet<>(path);
        childPath.add(raw);
        return fieldsOf(raw, GenericTypes.bindingsOf(type, Map.of()), depth, childPath);
    }

    /**
     * Element type when {@code type} is a transparent wrapper or a
     * collection, resolved through generic supertypes when the type itself
     * carries no argument ({@code class UserList extends
     * ArrayList<UserDto>}); {@code null} for ordinary DTOs, maps and
     * scalars. A raw wrapper/collection has an unknowable element and
     * yields {@link Object}, which extracts to no fields.
     */
    private static Type elementType(Type type, Class<?> raw) {
        if (!isTransparentWrapper(raw) && !isCollection(raw)
                && !hasTransparentOrCollectionSupertype(raw)) {
            return null;
        }
        Type element = searchElementType(type);
        return element != null ? element : Object.class;
    }

    private static boolean isTransparentWrapper(Class<?> raw) {
        return TRANSPARENT_WRAPPERS.contains(raw.getName())
                || (raw.isInterface()
                        && ("Page".equals(raw.getSimpleName())
                                || "Slice".equals(raw.getSimpleName())));
    }

    private static boolean isCollection(Class<?> raw) {
        return Collection.class.isAssignableFrom(raw) || raw == Iterable.class;
    }

    private static boolean hasTransparentOrCollectionSupertype(Class<?> raw) {
        Deque<Class<?>> queue = new ArrayDeque<>(List.of(raw));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Class<?> current = queue.removeFirst();
            if (!seen.add(current)) continue;
            if (current != raw
                    && (isTransparentWrapper(current) || isCollection(current))) {
                return true;
            }
            if (current.getSuperclass() != null) queue.add(current.getSuperclass());
            queue.addAll(List.of(current.getInterfaces()));
        }
        return false;
    }

    /** Breadth-first search of generic supertypes for a wrapper/collection argument. */
    private static Type searchElementType(Type type) {
        record Frame(Type type, Map<TypeVariable<?>, Type> bindings) {}
        Deque<Frame> queue = new ArrayDeque<>(List.of(new Frame(type, Map.of())));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Frame frame = queue.removeFirst();
            Class<?> raw = GenericTypes.rawClass(frame.type());
            if (raw == null || !seen.add(raw)) continue;
            Map<TypeVariable<?>, Type> bindings = new LinkedHashMap<>(frame.bindings());
            bindings.putAll(GenericTypes.bindingsOf(frame.type(), frame.bindings()));
            if (isTransparentWrapper(raw) || isCollection(raw)) {
                Type argument = GenericTypes.firstTypeArgument(frame.type());
                if (argument != null) return GenericTypes.resolve(argument, bindings);
            }
            if (raw.getGenericSuperclass() != null) {
                queue.add(new Frame(raw.getGenericSuperclass(), bindings));
            }
            for (Type iface : raw.getGenericInterfaces()) {
                queue.add(new Frame(iface, bindings));
            }
        }
        return null;
    }

    private static List<RequestBodyField> fieldsOf(Class<?> dto,
                                                   Map<TypeVariable<?>, Type> bindings,
                                                   int depth, Set<Class<?>> path) {
        List<RequestBodyField> fields = new ArrayList<>();
        if (dto.isRecord()) {
            for (RecordComponent component : dto.getRecordComponents()) {
                if (fields.size() >= MAX_FIELDS_PER_LEVEL) break;
                Annotation[] annotations =
                        DtoFieldAnnotations.mergedRecordComponent(dto, component);
                if (DtoFieldAnnotations.isIgnored(annotations)) continue;
                RequestBodyField field = safeToField(
                        DtoFieldAnnotations.jsonName(annotations, component.getName()),
                        () -> GenericTypes.resolve(component.getGenericType(), bindings),
                        depth, path, annotations);
                if (field != null) fields.add(field);
            }
            return List.copyOf(fields);
        }
        Set<String> seenNames = new HashSet<>();
        Class<?> current = dto;
        Map<TypeVariable<?>, Type> levelBindings = bindings;
        // Inherited fields included, subclass first so a shadowed field
        // wins; JDK superclasses contribute no JSON fields and are skipped.
        while (current != null && current != Object.class
                && !current.getPackageName().startsWith("java.")) {
            for (Field field : current.getDeclaredFields()) {
                if (fields.size() >= MAX_FIELDS_PER_LEVEL) return List.copyOf(fields);
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)
                        || field.isSynthetic()
                        || DtoFieldAnnotations.isIgnored(field.getAnnotations())) {
                    continue;
                }
                String name = DtoFieldAnnotations.jsonName(field.getAnnotations(), field.getName());
                if (!seenNames.add(name)) continue;
                Map<TypeVariable<?>, Type> fieldBindings = levelBindings;
                RequestBodyField extracted = safeToField(name,
                        () -> GenericTypes.resolve(field.getGenericType(), fieldBindings),
                        depth, path, field.getAnnotations());
                if (extracted != null) fields.add(extracted);
            }
            Type genericSuperclass = current.getGenericSuperclass();
            if (genericSuperclass == null) break;
            levelBindings = GenericTypes.bindingsOf(genericSuperclass, levelBindings);
            current = GenericTypes.rawClass(genericSuperclass);
        }
        return List.copyOf(fields);
    }

    /**
     * One field, or {@code null} when its type cannot be read (for example a
     * field type from an absent optional dependency): one unreadable field
     * must not lose the rest of the schema.
     */
    private static RequestBodyField safeToField(String name,
                                                java.util.function.Supplier<Type> type,
                                                int depth, Set<Class<?>> path,
                                                Annotation[] annotations) {
        try {
            return toField(name, type.get(), depth, path, annotations);
        } catch (Throwable t) {
            log.debug("[APIScope] Skipping unreadable DTO field {}: {}", name, t.toString());
            return null;
        }
    }

    private static RequestBodyField toField(String name, Type type, int depth,
                                            Set<Class<?>> path, Annotation[] annotations) {
        List<RequestBodyField> nested = depth < MAX_DEPTH
                ? fieldsForPayload(type, depth + 1, path) : List.of();
        List<String> constraints = DtoFieldAnnotations.constraintsOf(annotations);
        boolean required = DtoFieldAnnotations.jsonPropertyRequired(annotations)
                || constraints.stream()
                .anyMatch(c -> c.startsWith("NotNull") || c.startsWith("NotBlank")
                        || c.startsWith("NotEmpty"));
        return new RequestBodyField(name, GenericTypes.renderType(type), nested,
                required, constraints);
    }

    /** Application DTOs only: not JDK types, primitives, enums, maps or collections. */
    private static boolean isDto(Class<?> type) {
        if (type.isPrimitive() || type.isEnum() || type.isArray() || type.isInterface()) {
            return false;
        }
        if (Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type)) {
            return false;
        }
        String pkg = type.getPackageName();
        return !pkg.startsWith("java.") && !pkg.startsWith("javax.") && !pkg.startsWith("jakarta.")
                && !pkg.startsWith("org.springframework.");
    }
}
