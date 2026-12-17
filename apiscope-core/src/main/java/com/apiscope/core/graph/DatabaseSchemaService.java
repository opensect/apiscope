package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Database schema view: tables/columns/relations from the JPA
 * metamodel (reflection only — no JPA dependency), plus endpoints
 * inferred to reach each table.
 *
 * <p>Endpoint linking is inference and is labelled as such: a
 * repository bean whose generic {@code Repository<Entity, Id>}
 * supertype names the entity (falling back to the
 * {@code <Entity>Repository} naming convention) is walked backwards
 * through the bean graph to every controller that can reach it, and
 * those controllers' local endpoints are attached to the table.</p>
 *
 * <p>Without JPA the result is an honest empty state
 * ({@code available=false} with a plain-English reason), never an
 * exception. The schema is static after startup, so it is cached.</p>
 */
@Service("apiscopeDatabaseSchemaService")
public class DatabaseSchemaService {

    private static final Logger log =
            LoggerFactory.getLogger(DatabaseSchemaService.class);
    private static final int MAX_WARNINGS = 50;
    private static final int MAX_LINKED_ENDPOINTS_PER_TABLE = 100;
    private static final String NO_JPA_REASON =
            "No JPA EntityManagerFactory was found in this application, "
                    + "so there is no database schema to show. "
                    + "Add Spring Data JPA (or another JPA provider) "
                    + "to enable this view.";

    /** Metamodel plus an optional permanent warning (multiple factories). */
    record MetamodelLookup(Object metamodel, String warning) {}

    private final Supplier<MetamodelLookup> metamodelSupplier;
    private final BeanGraphService beanGraphService;
    private final ApiScopeProperties properties;

    private volatile DatabaseSchemaResponse cached;

    @Autowired
    public DatabaseSchemaService(ApplicationContext context,
                                 BeanGraphService beanGraphService,
                                 ApiScopeProperties properties) {
        this.metamodelSupplier = () -> findMetamodel(context);
        this.beanGraphService = beanGraphService;
        this.properties = properties;
    }

    /** Seam for tests: supply a (fake) metamodel, or null for "no JPA". */
    DatabaseSchemaService(Supplier<Object> metamodelSupplier,
                          BeanGraphService beanGraphService,
                          ApiScopeProperties properties) {
        this.metamodelSupplier = () -> new MetamodelLookup(
                metamodelSupplier == null ? null : metamodelSupplier.get(), null);
        this.beanGraphService = beanGraphService;
        this.properties = properties;
    }

    /**
     * The database schema. Only a successful, complete result is cached;
     * no-JPA, failures and failed endpoint linking are recomputed on the
     * next request (a factory bean may appear, or the scan may finish).
     * Never throws.
     */
    public DatabaseSchemaResponse schema() {
        DatabaseSchemaResponse local = cached;
        if (local != null) return local;
        synchronized (this) {
            if (cached != null) return cached;
            Computed computed = compute();
            if (computed.cacheable()) cached = computed.response();
            return computed.response();
        }
    }

    private record Computed(DatabaseSchemaResponse response, boolean cacheable) {}

    private Computed compute() {
        List<String> warnings = new ArrayList<>();
        try {
            MetamodelLookup lookup = metamodelSupplier.get();
            Object metamodel = lookup == null ? null : lookup.metamodel();
            if (lookup != null && lookup.warning() != null) {
                warn(warnings, lookup.warning());
            }
            if (metamodel == null) {
                return new Computed(new DatabaseSchemaResponse(false, NO_JPA_REASON,
                        System.currentTimeMillis(), List.of(), false, warnings),
                        false);
            }
            JpaMetamodelExtractor.Result extracted = JpaMetamodelExtractor.extract(
                    metamodel, properties.graph().maxNodes(),
                    warning -> warn(warnings, warning));
            LinkResult linked = linkEndpoints(extracted.tables(), warnings);
            return new Computed(new DatabaseSchemaResponse(true, null,
                    System.currentTimeMillis(), linked.tables(),
                    extracted.truncated(), warnings), linked.complete());
        } catch (Throwable ex) {
            log.debug("[APIScope] Database schema failed", ex);
            warn(warnings, "The database schema could not be read ("
                    + ex.getClass().getSimpleName() + ").");
            return new Computed(new DatabaseSchemaResponse(false,
                    "The JPA metamodel could not be read, so no database "
                            + "schema can be shown.",
                    System.currentTimeMillis(), List.of(), false, warnings),
                    false);
        }
    }

    /**
     * Finds the JPA metamodel reflectively: the
     * {@code jakarta.persistence.EntityManagerFactory} bean (when JPA
     * is on the classpath at all), then its {@code getMetamodel()}.
     * Returns null when there is no JPA — a normal state, not an error.
     */
    private static MetamodelLookup findMetamodel(ApplicationContext context) {
        try {
            Class<?> emfType = Class.forName("jakarta.persistence.EntityManagerFactory");
            Map<String, ?> factories = context.getBeansOfType(emfType);
            String warning = factories.size() > 1
                    ? "This application has " + factories.size()
                            + " JPA EntityManagerFactory beans; only the first "
                            + "one's database schema is shown."
                    : null;
            for (Object factory : factories.values()) {
                if (factory == null) continue;
                try {
                    Object metamodel = emfType.getMethod("getMetamodel").invoke(factory);
                    if (metamodel != null) return new MetamodelLookup(metamodel, warning);
                } catch (Throwable ignored) {
                    // Try the next factory bean.
                }
            }
            return new MetamodelLookup(null, warning);
        } catch (Throwable ignored) {
            // No JPA on the classpath, or no factory bean: honest empty.
        }
        return new MetamodelLookup(null, null);
    }

    // ---- endpoint linking (inferred) -------------------------------------

    private record LinkResult(List<DatabaseSchemaResponse.Table> tables,
                              boolean complete) {}

    private LinkResult linkEndpoints(
            List<DatabaseSchemaResponse.Table> tables, List<String> warnings) {
        try {
            Map<String, BeanCandidate> candidates = beanGraphService.candidates();
            BeanGraphResponse graph = beanGraphService.graph();
            if (tables.isEmpty()) return new LinkResult(tables, true);
            if (candidates.isEmpty()) {
                // Cache only when the bean graph itself is settled; a
                // transient graph (scan pending, failure) may link later.
                return new LinkResult(tables, beanGraphService.snapshotCacheable());
            }

            // Reverse adjacency: target bean -> beans that depend on it.
            Map<String, List<String>> dependents = new HashMap<>();
            for (BeanGraphResponse.Edge edge : graph.edges()) {
                dependents.computeIfAbsent(edge.target(), ignored -> new ArrayList<>())
                        .add(edge.source());
            }
            Map<String, BeanGraphResponse.Node> nodesById = new HashMap<>();
            for (BeanGraphResponse.Node node : graph.nodes()) {
                nodesById.put(node.id(), node);
            }
            List<BeanCandidate> repositories = candidates.values().stream()
                    .filter(candidate -> BeanTypes.REPOSITORY.equals(candidate.layer()))
                    .toList();

            List<DatabaseSchemaResponse.Table> linked = new ArrayList<>();
            for (DatabaseSchemaResponse.Table table : tables) {
                linked.add(table.withLinkedEndpoints(linkedEndpoints(
                        table, repositories, dependents, nodesById)));
            }
            return new LinkResult(linked, true);
        } catch (Throwable ex) {
            warn(warnings, "Endpoints could not be linked to tables ("
                    + ex.getClass().getSimpleName()
                    + "); tables are shown without linked endpoints.");
            return new LinkResult(tables, false);
        }
    }

    private List<DatabaseSchemaResponse.LinkedEndpoint> linkedEndpoints(
            DatabaseSchemaResponse.Table table,
            List<BeanCandidate> repositories,
            Map<String, List<String>> dependents,
            Map<String, BeanGraphResponse.Node> nodesById) {
        Map<String, DatabaseSchemaResponse.LinkedEndpoint> found = new LinkedHashMap<>();
        for (BeanCandidate repository : repositories) {
            if (!repositoryServes(repository, table)) continue;
            for (BeanGraphResponse.Node controller
                    : controllersReaching(repository.name(), dependents, nodesById)) {
                for (BeanGraphResponse.EndpointRef endpoint : controller.endpoints()) {
                    String key = endpoint.method() + " " + endpoint.path()
                            + " via " + repository.name();
                    found.putIfAbsent(key, new DatabaseSchemaResponse.LinkedEndpoint(
                            endpoint.method(), endpoint.path(), controller.label(),
                            repository.name(), true));
                    if (found.size() >= MAX_LINKED_ENDPOINTS_PER_TABLE) {
                        return List.copyOf(found.values());
                    }
                }
            }
        }
        return List.copyOf(found.values());
    }

    /** Breadth-first walk from a repository up to the controllers above it. */
    private List<BeanGraphResponse.Node> controllersReaching(
            String repositoryName, Map<String, List<String>> dependents,
            Map<String, BeanGraphResponse.Node> nodesById) {
        List<BeanGraphResponse.Node> controllers = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(repositoryName);
        visited.add(repositoryName);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (String dependent : dependents.getOrDefault(current, List.of())) {
                if (!visited.add(dependent)) continue;
                BeanGraphResponse.Node node = nodesById.get(dependent);
                if (node != null && BeanTypes.CONTROLLER.equals(node.layer())) {
                    controllers.add(node);
                }
                queue.add(dependent);
            }
        }
        return controllers;
    }

    /**
     * Whether a repository serves an entity: its generic
     * {@code Repository<Entity, Id>} supertype names the entity class,
     * or (fallback convention) it is named {@code <Entity>Repository}.
     */
    private boolean repositoryServes(BeanCandidate repository,
                                     DatabaseSchemaResponse.Table table) {
        if (table.entityClassName() == null) return false;
        Set<String> entityTypeNames = new HashSet<>();
        collectRepositoryEntityTypes(repository.type(), entityTypeNames, new HashSet<>());
        if (entityTypeNames.contains(table.entityClassName())) return true;
        if (!entityTypeNames.isEmpty()) return false; // typed for another entity
        String entitySimpleName = table.entityClassName()
                .substring(table.entityClassName().lastIndexOf('.') + 1);
        return repository.type().getSimpleName().equals(entitySimpleName + "Repository");
    }

    /**
     * Entity type arguments of every {@code Repository<Entity, Id>}-style
     * generic supertype in the hierarchy, resolving type variables
     * through intermediate interfaces where possible.
     */
    private void collectRepositoryEntityTypes(Class<?> type, Set<String> entityTypeNames,
                                              Set<Type> seen) {
        collectRepositoryEntityTypes(type, Map.of(), entityTypeNames, seen);
    }

    private void collectRepositoryEntityTypes(
            Type type, Map<String, Type> bindings,
            Set<String> entityTypeNames, Set<Type> seen) {
        if (type == null || !seen.add(type)) return;
        try {
            Class<?> raw = rawClass(type);
            if (raw == null) return;
            Map<String, Type> nextBindings = new HashMap<>(bindings);
            if (type instanceof ParameterizedType parameterized) {
                Type[] arguments = parameterized.getActualTypeArguments();
                var parameters = raw.getTypeParameters();
                for (int i = 0; i < Math.min(arguments.length, parameters.length); i++) {
                    nextBindings.put(parameters[i].getName(),
                            resolve(arguments[i], bindings));
                }
                if (isSpringDataRepository(raw) && arguments.length > 0) {
                    Class<?> entity = rawClass(resolve(arguments[0], bindings));
                    if (entity != null) entityTypeNames.add(entity.getName());
                }
            }
            for (Type iface : raw.getGenericInterfaces()) {
                collectRepositoryEntityTypes(iface, nextBindings, entityTypeNames, seen);
            }
            collectRepositoryEntityTypes(raw.getGenericSuperclass(),
                    nextBindings, entityTypeNames, seen);
        } catch (Throwable ignored) {
            // Unloadable supertype: skip this branch.
        }
    }

    private static boolean isSpringDataRepository(Class<?> raw) {
        String name = raw.getName();
        return name.equals("org.springframework.data.repository.Repository")
                || (name.startsWith("org.springframework.data.")
                        && name.contains(".repository.")
                        && raw.getSimpleName().endsWith("Repository"));
    }

    private static Type resolve(Type type, Map<String, Type> bindings) {
        if (type instanceof java.lang.reflect.TypeVariable<?> variable) {
            Type bound = bindings.get(variable.getName());
            return bound == null ? type : bound;
        }
        return type;
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> clazz) return clazz;
        if (type instanceof ParameterizedType parameterized
                && parameterized.getRawType() instanceof Class<?> clazz) {
            return clazz;
        }
        return null;
    }

    private static void warn(List<String> warnings, String warning) {
        if (warnings.size() < MAX_WARNINGS) warnings.add(warning);
    }
}
