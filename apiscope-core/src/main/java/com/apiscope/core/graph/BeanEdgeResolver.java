package com.apiscope.core.graph;

import org.springframework.beans.PropertyValue;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanDefinitionHolder;
import org.springframework.beans.factory.config.BeanReference;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.ConstructorArgumentValues;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Works out "bean A depends on bean B" edges from two kinds of evidence:
 *
 * <ol>
 *   <li><b>bean-reference</b> — the bean definition itself names the
 *       target (constructor argument, property value, factory bean or
 *       {@code dependsOn}). This is exact.</li>
 *   <li><b>type-match</b> — a constructor parameter, or an
 *       {@code @Autowired}/{@code @Inject}/{@code @Resource} field or
 *       setter, whose type matches candidate beans. Annotation checks
 *       are by name, so no AOP/JPA/Spring-Data type is imported. When
 *       several beans match and a name/qualifier singles one out, only
 *       that edge is drawn; otherwise all matches are drawn (that is
 *       what Spring would have to choose between).</li>
 * </ol>
 *
 * <p>Every step is defensive: a bean whose class cannot be fully
 * inspected contributes fewer edges and a warning, never an exception.
 * Edges per bean are capped so a hub bean cannot flood the graph.</p>
 */
final class BeanEdgeResolver {

    static final String KIND_BEAN_REFERENCE = "bean-reference";
    static final String KIND_TYPE_MATCH = "type-match";
    static final int MAX_EDGES_PER_BEAN = 50;

    private static final Set<String> INJECTION_ANNOTATIONS = Set.of(
            "org.springframework.beans.factory.annotation.Autowired",
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource");

    private BeanEdgeResolver() {}

    /** One injection point: the wanted type plus name/qualifier hints. */
    private record Dependency(Class<?> type, String nameHint, String qualifier) {}

    static List<BeanGraphResponse.Edge> resolve(
            Map<String, BeanCandidate> candidates,
            ConfigurableListableBeanFactory beanFactory,
            Consumer<String> warn) {
        // source -> (target -> kind); bean-reference wins over type-match.
        Map<String, Map<String, String>> edges = new LinkedHashMap<>();
        for (BeanCandidate source : candidates.values()) {
            try {
                if (beanFactory != null) {
                    definitionEdges(source, candidates, beanFactory, edges);
                }
            } catch (Throwable ex) {
                warn.accept("Dependencies of bean '" + source.name()
                        + "' could not be read from its bean definition ("
                        + ex.getClass().getSimpleName() + ").");
            }
            try {
                typeEdges(source, candidates, edges);
            } catch (Throwable ex) {
                warn.accept("Dependencies of bean '" + source.name()
                        + "' could not be inferred from its type ("
                        + ex.getClass().getSimpleName() + ").");
            }
        }
        List<BeanGraphResponse.Edge> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> bySource : edges.entrySet()) {
            List<Map.Entry<String, String>> targets =
                    new ArrayList<>(bySource.getValue().entrySet());
            targets.sort(Comparator
                    .comparingInt((Map.Entry<String, String> e) -> BeanTypes.layerPriority(
                            candidates.get(e.getKey()).layer()))
                    .thenComparing(Map.Entry::getKey));
            if (targets.size() > MAX_EDGES_PER_BEAN) {
                warn.accept("Bean '" + bySource.getKey() + "' has "
                        + targets.size() + " dependencies; only the first "
                        + MAX_EDGES_PER_BEAN + " are shown.");
                targets = targets.subList(0, MAX_EDGES_PER_BEAN);
            }
            for (Map.Entry<String, String> target : targets) {
                result.add(new BeanGraphResponse.Edge(
                        bySource.getKey(), target.getKey(), target.getValue()));
            }
        }
        result.sort(Comparator.comparing(BeanGraphResponse.Edge::source)
                .thenComparing(BeanGraphResponse.Edge::target));
        return result;
    }

    private static void addEdge(Map<String, Map<String, String>> edges,
                                Map<String, BeanCandidate> candidates,
                                String source, String target, String kind) {
        if (target == null || target.equals(source)
                || !candidates.containsKey(target)) {
            return;
        }
        edges.computeIfAbsent(source, ignored -> new LinkedHashMap<>())
                .merge(target, kind, (existing, next) ->
                        KIND_BEAN_REFERENCE.equals(existing) ? existing : next);
    }

    // ---- bean-definition references -------------------------------------

    private static void definitionEdges(BeanCandidate source,
                                        Map<String, BeanCandidate> candidates,
                                        ConfigurableListableBeanFactory beanFactory,
                                        Map<String, Map<String, String>> edges) {
        if (!beanFactory.containsBeanDefinition(source.name())) return;
        BeanDefinition definition = beanFactory.getBeanDefinition(source.name());
        collectFromDefinition(definition, source, candidates, edges, 0);
    }

    private static void collectFromDefinition(BeanDefinition definition,
                                              BeanCandidate source,
                                              Map<String, BeanCandidate> candidates,
                                              Map<String, Map<String, String>> edges,
                                              int depth) {
        if (definition == null || depth > 4) return;
        addEdge(edges, candidates, source.name(),
                definition.getFactoryBeanName(), KIND_BEAN_REFERENCE);
        String[] dependsOn = definition.getDependsOn();
        if (dependsOn != null) {
            for (String dependency : dependsOn) {
                addEdge(edges, candidates, source.name(), dependency,
                        KIND_BEAN_REFERENCE);
            }
        }
        ConstructorArgumentValues constructorArgs =
                definition.getConstructorArgumentValues();
        for (ConstructorArgumentValues.ValueHolder holder
                : constructorArgs.getGenericArgumentValues()) {
            collectFromValue(holder.getValue(), source, candidates, edges, depth);
        }
        for (ConstructorArgumentValues.ValueHolder holder
                : constructorArgs.getIndexedArgumentValues().values()) {
            collectFromValue(holder.getValue(), source, candidates, edges, depth);
        }
        for (PropertyValue property : definition.getPropertyValues().getPropertyValueList()) {
            collectFromValue(property.getValue(), source, candidates, edges, depth);
        }
    }

    private static void collectFromValue(Object value, BeanCandidate source,
                                         Map<String, BeanCandidate> candidates,
                                         Map<String, Map<String, String>> edges,
                                         int depth) {
        if (value == null || depth > 6) return;
        if (value instanceof BeanReference reference) {
            addEdge(edges, candidates, source.name(), reference.getBeanName(),
                    KIND_BEAN_REFERENCE);
        } else if (value instanceof BeanDefinitionHolder holder) {
            collectFromDefinition(holder.getBeanDefinition(), source, candidates,
                    edges, depth + 1);
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                collectFromValue(item, source, candidates, edges, depth + 1);
            }
        } else if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) {
                collectFromValue(item, source, candidates, edges, depth + 1);
            }
        } else if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                collectFromValue(java.lang.reflect.Array.get(value, i),
                        source, candidates, edges, depth + 1);
            }
        }
    }

    // ---- type matching ---------------------------------------------------

    private static void typeEdges(BeanCandidate source,
                                  Map<String, BeanCandidate> candidates,
                                  Map<String, Map<String, String>> edges) {
        for (Dependency dependency : dependenciesOf(source.type())) {
            for (BeanCandidate target : match(source, dependency, candidates)) {
                addEdge(edges, candidates, source.name(), target.name(),
                        KIND_TYPE_MATCH);
            }
        }
    }

    private static List<BeanCandidate> match(BeanCandidate source, Dependency dependency,
                                             Map<String, BeanCandidate> candidates) {
        if (dependency.qualifier() != null) {
            BeanCandidate qualified = candidates.get(dependency.qualifier());
            if (qualified != null && !qualified.name().equals(source.name())) {
                return List.of(qualified);
            }
        }
        List<BeanCandidate> assignable = new ArrayList<>();
        for (BeanCandidate candidate : candidates.values()) {
            if (candidate.name().equals(source.name())) continue;
            try {
                if (dependency.type().isAssignableFrom(candidate.type())) {
                    assignable.add(candidate);
                }
            } catch (Throwable ignored) {
                // Unloadable candidate type: not a match.
            }
        }
        if (assignable.size() <= 1) return assignable;
        // Several matches: a clear name/package winner is the one Spring
        // would pick; without one, show all of them honestly.
        BeanCandidate best = null;
        int bestScore = 0;
        boolean tied = false;
        for (BeanCandidate candidate : assignable) {
            int score = score(source, dependency, candidate);
            if (score > bestScore) {
                best = candidate;
                bestScore = score;
                tied = false;
            } else if (score == bestScore && score > 0) {
                tied = true;
            }
        }
        if (best != null && !tied && bestScore >= 2) return List.of(best);
        return assignable;
    }

    private static int score(BeanCandidate source, Dependency dependency,
                             BeanCandidate candidate) {
        int score = 0;
        if (dependency.nameHint() != null
                && dependency.nameHint().equals(candidate.name())) score += 4;
        if (candidate.type().getSimpleName().equals(dependency.type().getSimpleName())) {
            score += 2;
        }
        if (candidate.name().equals(decapitalise(dependency.type().getSimpleName()))) {
            score += 2;
        }
        if (candidate.type().getPackageName() != null
                && candidate.type().getPackageName()
                        .equals(source.type().getPackageName())) score += 1;
        return score;
    }

    private static String decapitalise(String name) {
        if (name == null || name.isEmpty()) return name;
        if (name.length() > 1 && Character.isUpperCase(name.charAt(0))
                && Character.isUpperCase(name.charAt(1))) return name;
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /** Injection points declared by a type: constructor params, annotated fields/setters. */
    private static List<Dependency> dependenciesOf(Class<?> type) {
        List<Dependency> dependencies = new ArrayList<>();
        if (type == null || type.isInterface()) return dependencies;
        for (Constructor<?> constructor : injectionConstructors(type)) {
            for (Parameter parameter : constructor.getParameters()) {
                addDependency(dependencies, parameter.getParameterizedType(),
                        parameterName(parameter), qualifierOf(parameter));
            }
        }
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Field field : declaredFields(current)) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                if (isInjectionPoint(field)) {
                    addDependency(dependencies, field.getGenericType(),
                            field.getName(), qualifierOf(field));
                }
            }
            for (Method method : declaredMethods(current)) {
                if (Modifier.isStatic(method.getModifiers())
                        || method.getParameterCount() != 1) continue;
                if (isInjectionPoint(method)) {
                    Parameter parameter = method.getParameters()[0];
                    addDependency(dependencies, parameter.getParameterizedType(),
                            parameterName(parameter), qualifierOf(method));
                }
            }
        }
        return dependencies;
    }

    /**
     * Spring injects through the single constructor, or the
     * {@code @Autowired}/{@code @Inject} one when there are several.
     * With several unannotated constructors there is no clear injection
     * point, so none is guessed.
     */
    private static List<Constructor<?>> injectionConstructors(Class<?> type) {
        Constructor<?>[] constructors;
        try {
            constructors = type.getDeclaredConstructors();
        } catch (Throwable ignored) {
            return List.of();
        }
        List<Constructor<?>> annotated = new ArrayList<>();
        for (Constructor<?> constructor : constructors) {
            if (isInjectionPoint(constructor)) annotated.add(constructor);
        }
        if (!annotated.isEmpty()) return annotated;
        if (constructors.length == 1) return List.of(constructors[0]);
        return List.of();
    }

    private static Field[] declaredFields(Class<?> type) {
        try {
            return type.getDeclaredFields();
        } catch (Throwable ignored) {
            return new Field[0];
        }
    }

    private static Method[] declaredMethods(Class<?> type) {
        try {
            return type.getDeclaredMethods();
        } catch (Throwable ignored) {
            return new Method[0];
        }
    }

    private static boolean isInjectionPoint(AnnotatedElement element) {
        Set<String> names = BeanTypes.annotationNames(element);
        for (String injection : INJECTION_ANNOTATIONS) {
            if (names.contains(injection)) return true;
        }
        return false;
    }

    private static void addDependency(List<Dependency> dependencies, Type genericType,
                                      String nameHint, String qualifier) {
        Class<?> type = rawDependencyType(genericType);
        if (type == null || type.isPrimitive() || type.isEnum()
                || BeanTypes.isFramework(type)) {
            return;
        }
        dependencies.add(new Dependency(type, nameHint, qualifier));
    }

    /**
     * The bean type behind an injection point: unwraps
     * {@code Collection<X>}, {@code Map<K,X>}, {@code Optional<X>},
     * {@code ObjectProvider<X>}, arrays and wildcards to {@code X}.
     */
    private static Class<?> rawDependencyType(Type type) {
        if (type instanceof Class<?> clazz) {
            return clazz.isArray() ? clazz.getComponentType() : clazz;
        }
        if (type instanceof ParameterizedType parameterized) {
            Class<?> raw = rawDependencyType(parameterized.getRawType());
            if (raw == null) return null;
            Type[] arguments = parameterized.getActualTypeArguments();
            if (Collection.class.isAssignableFrom(raw)
                    || raw.getName().equals("java.util.Optional")
                    || raw.getSimpleName().equals("ObjectProvider")
                    || raw.getSimpleName().equals("Provider")) {
                return arguments.length > 0 ? rawDependencyType(arguments[0]) : null;
            }
            if (Map.class.isAssignableFrom(raw)) {
                return arguments.length > 1 ? rawDependencyType(arguments[1]) : null;
            }
            return raw;
        }
        if (type instanceof WildcardType wildcard) {
            Type[] upper = wildcard.getUpperBounds();
            return upper.length > 0 ? rawDependencyType(upper[0]) : null;
        }
        if (type instanceof TypeVariable<?> variable) {
            Type[] bounds = variable.getBounds();
            return bounds.length > 0 ? rawDependencyType(bounds[0]) : null;
        }
        return null;
    }

    private static String parameterName(Parameter parameter) {
        try {
            String name = parameter.getName();
            // Without -parameters, names are arg0/arg1: not a hint.
            return name == null || name.matches("arg\\d+") ? null : name;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** {@code @Qualifier("x")} / {@code @Resource(name="x")} value, read reflectively. */
    private static String qualifierOf(AnnotatedElement element) {
        try {
            for (Annotation annotation : element.getDeclaredAnnotations()) {
                String name = annotation.annotationType().getName();
                String attribute = null;
                if (name.equals("org.springframework.beans.factory.annotation.Qualifier")) {
                    attribute = "value";
                } else if (name.endsWith(".Resource")) {
                    attribute = "name";
                }
                if (attribute == null) continue;
                Object value = annotation.annotationType()
                        .getMethod(attribute).invoke(annotation);
                if (value instanceof String text && !text.isBlank()) return text.trim();
            }
        } catch (Throwable ignored) {
            // Qualifier is a hint only; ignore failures.
        }
        return null;
    }
}
