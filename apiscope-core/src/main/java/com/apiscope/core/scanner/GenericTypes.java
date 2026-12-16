package com.apiscope.core.scanner;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Small generic-type algebra shared by the scanner: raw-class lookup,
 * type-variable substitution (so {@code ApiResponse<UserDto>} can resolve a
 * {@code T data} field to {@code UserDto}), bindings extraction, and the
 * simple type rendering used in endpoint metadata
 * ({@code List<UserDto>}, {@code String[]}, {@code ? extends UserDto}).
 *
 * <p>Substitution produces lightweight {@link ParameterizedType} /
 * {@link WildcardType} / {@link GenericArrayType} values; they are only
 * ever read back through this class, never handed to frameworks.</p>
 */
final class GenericTypes {

    private GenericTypes() {}

    /** Erasure of a type, or {@code null} when it has none (unbounded wildcard/variable). */
    static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> clazz) return clazz;
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> clazz) {
            return clazz;
        }
        if (type instanceof WildcardType wildcard) {
            Type[] upper = wildcard.getUpperBounds();
            return upper.length > 0 && upper[0] != Object.class ? rawClass(upper[0]) : null;
        }
        if (type instanceof TypeVariable<?> variable) {
            Type[] bounds = variable.getBounds();
            return bounds.length > 0 && bounds[0] != Object.class ? rawClass(bounds[0]) : null;
        }
        return null;
    }

    /**
     * Substitutes type variables using {@code bindings}, recursively inside
     * parameterized, array and wildcard types. Unbound variables are left
     * as-is (rendered by name, with no fields extracted for them beyond a
     * concrete bound).
     */
    static Type resolve(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type == null || bindings.isEmpty()) return type;
        if (type instanceof TypeVariable<?> variable) {
            Type bound = bindings.get(variable);
            return bound == null || bound.equals(variable) ? variable : resolve(bound, bindings);
        }
        if (type instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            Type[] resolved = Arrays.stream(args)
                    .map(arg -> resolve(arg, bindings)).toArray(Type[]::new);
            return Arrays.equals(args, resolved) ? pt
                    : new ResolvedParameterizedType(pt.getRawType(), pt.getOwnerType(), resolved);
        }
        if (type instanceof GenericArrayType array) {
            Type component = resolve(array.getGenericComponentType(), bindings);
            if (component.equals(array.getGenericComponentType())) return array;
            return component instanceof Class<?> clazz
                    ? java.lang.reflect.Array.newInstance(clazz, 0).getClass()
                    : new ResolvedGenericArrayType(component);
        }
        if (type instanceof WildcardType wildcard) {
            Type[] upper = resolveAll(wildcard.getUpperBounds(), bindings);
            Type[] lower = resolveAll(wildcard.getLowerBounds(), bindings);
            return Arrays.equals(upper, wildcard.getUpperBounds())
                    && Arrays.equals(lower, wildcard.getLowerBounds())
                    ? wildcard : new ResolvedWildcardType(upper, lower);
        }
        return type;
    }

    private static Type[] resolveAll(Type[] types, Map<TypeVariable<?>, Type> bindings) {
        return Arrays.stream(types).map(type -> resolve(type, bindings)).toArray(Type[]::new);
    }

    /**
     * Type-variable bindings declared by a parameterized type, with the
     * actual arguments first resolved through {@code outer} bindings. For a
     * plain class (or a raw generic type) there are no bindings: its type
     * variables stay unbound rather than being guessed.
     */
    static Map<TypeVariable<?>, Type> bindingsOf(Type type,
                                                 Map<TypeVariable<?>, Type> outer) {
        if (!(type instanceof ParameterizedType pt)
                || !(pt.getRawType() instanceof Class<?> raw)) {
            return Map.of();
        }
        TypeVariable<?>[] variables = raw.getTypeParameters();
        Type[] arguments = pt.getActualTypeArguments();
        Map<TypeVariable<?>, Type> bindings = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(variables.length, arguments.length); i++) {
            Type argument = resolve(arguments[i], outer);
            if (!argument.equals(variables[i])) bindings.put(variables[i], argument);
        }
        return Map.copyOf(bindings);
    }

    /** First actual type argument of a parameterized type, or {@code null}. */
    static Type firstTypeArgument(Type type) {
        if (type instanceof ParameterizedType pt && pt.getActualTypeArguments().length > 0) {
            return pt.getActualTypeArguments()[0];
        }
        return null;
    }

    /** Simple rendering with generics, e.g. {@code Map<String, List<User>>}. */
    static String renderType(Type type) {
        if (type == null) return "Object";
        if (type instanceof Class<?> clazz) {
            return clazz.isArray() ? renderType(clazz.getComponentType()) + "[]"
                    : clazz.getSimpleName();
        }
        if (type instanceof ParameterizedType pt) {
            String args = Arrays.stream(pt.getActualTypeArguments())
                    .map(GenericTypes::renderType)
                    .collect(Collectors.joining(", "));
            return renderType(pt.getRawType()) + "<" + args + ">";
        }
        if (type instanceof WildcardType wildcard) {
            Type[] lower = wildcard.getLowerBounds();
            if (lower.length > 0 && lower[0] != Object.class) {
                return "? super " + renderType(lower[0]);
            }
            Type[] upper = wildcard.getUpperBounds();
            if (upper.length > 0 && upper[0] != Object.class) {
                return "? extends " + renderType(upper[0]);
            }
            return "?";
        }
        if (type instanceof TypeVariable<?> variable) return variable.getName();
        if (type instanceof GenericArrayType array) {
            return renderType(array.getGenericComponentType()) + "[]";
        }
        return type.getTypeName();
    }

    /** Fully-qualified rendering, unique enough to key the field cache. */
    static String typeKey(Type type) {
        if (type == null) return "null";
        if (type instanceof Class<?> clazz) {
            return clazz.isArray() ? typeKey(clazz.getComponentType()) + "[]" : clazz.getName();
        }
        if (type instanceof ParameterizedType pt) {
            String args = Arrays.stream(pt.getActualTypeArguments())
                    .map(GenericTypes::typeKey)
                    .collect(Collectors.joining(","));
            return typeKey(pt.getRawType()) + "<" + args + ">";
        }
        if (type instanceof WildcardType wildcard) {
            Type[] lower = wildcard.getLowerBounds();
            return "?:" + typeKey(wildcard.getUpperBounds()[0])
                    + ":" + (lower.length > 0 ? typeKey(lower[0]) : "null");
        }
        if (type instanceof TypeVariable<?> variable) {
            return variable.getName() + ":" + typeKey(variable.getBounds()[0]);
        }
        if (type instanceof GenericArrayType array) {
            return typeKey(array.getGenericComponentType()) + "[]";
        }
        return type.getTypeName();
    }

    private record ResolvedParameterizedType(Type rawType, Type ownerType, Type[] arguments)
            implements ParameterizedType {
        @Override public Type[] getActualTypeArguments() { return arguments.clone(); }
        @Override public Type getRawType() { return rawType; }
        @Override public Type getOwnerType() { return ownerType; }
        @Override public String getTypeName() { return typeKey(this); }
    }

    private record ResolvedWildcardType(Type[] upperBounds, Type[] lowerBounds)
            implements WildcardType {
        @Override public Type[] getUpperBounds() { return upperBounds.clone(); }
        @Override public Type[] getLowerBounds() { return lowerBounds.clone(); }
        @Override public String getTypeName() { return renderType(this); }
    }

    private record ResolvedGenericArrayType(Type componentType) implements GenericArrayType {
        @Override public Type getGenericComponentType() { return componentType; }
        @Override public String getTypeName() { return typeKey(this); }
    }
}
