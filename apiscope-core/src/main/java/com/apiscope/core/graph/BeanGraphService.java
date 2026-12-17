package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.EndpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the application bean dependency graph (feature: bean graph)
 * from the live {@link ApplicationContext}.
 *
 * <p>Only application beans become nodes: infrastructure-role, abstract
 * and scoped-proxy definitions are skipped, as are framework packages
 * (Spring, Hibernate, Jackson, Micrometer, Apache, JDK, APIScope
 * itself). Proxies are unwrapped to the type a human recognises.
 * Controller nodes carry their local endpoints. The graph is capped at
 * {@code apiscope.graph.max-beans} (controllers, repositories and
 * services survive truncation first) and cached after first compute —
 * the bean set does not change after startup.</p>
 *
 * <p>Never throws into the host app: any failure degrades to a partial
 * graph plus plain-English warnings.</p>
 */
@Service("apiscopeBeanGraphService")
public class BeanGraphService {

    private static final Logger log = LoggerFactory.getLogger(BeanGraphService.class);
    private static final int MAX_WARNINGS = 50;

    private final ApplicationContext context;
    private final EndpointRepository endpointRepository;
    private final Environment environment;
    private final ApiScopeProperties properties;

    private volatile Snapshot cached;

    /**
     * Graph plus the included bean types (for schema linking).
     * {@code cacheable} is false for failures and transient states (for
     * example controllers seen before the endpoint scan finished): those
     * are recomputed on the next request instead of being cached forever.
     */
    record Snapshot(BeanGraphResponse graph, Map<String, BeanCandidate> candidates,
                    boolean cacheable) {}

    public BeanGraphService(ApplicationContext context,
                            EndpointRepository endpointRepository,
                            Environment environment,
                            ApiScopeProperties properties) {
        this.context = context;
        this.endpointRepository = endpointRepository;
        this.environment = environment;
        this.properties = properties;
    }

    /** The bean graph; computed once, then cached. Never throws. */
    public BeanGraphResponse graph() {
        return snapshot().graph();
    }

    /** Included application beans by name (empty if the graph failed). */
    Map<String, BeanCandidate> candidates() {
        return snapshot().candidates();
    }

    /** Whether the current graph is a settled, cacheable result. */
    boolean snapshotCacheable() {
        return snapshot().cacheable();
    }

    private Snapshot snapshot() {
        Snapshot local = cached;
        if (local != null) return local;
        synchronized (this) {
            if (cached != null) return cached;
            Snapshot computed = compute();
            if (computed.cacheable()) cached = computed;
            return computed;
        }
    }

    private Snapshot compute() {
        List<String> warnings = new ArrayList<>();
        try {
            return build(warnings);
        } catch (Throwable ex) {
            log.debug("[APIScope] Bean graph failed", ex);
            warnings.add("The bean graph could not be built ("
                    + ex.getClass().getSimpleName()
                    + "); no beans are shown. The application itself is unaffected.");
            return new Snapshot(new BeanGraphResponse(
                    System.currentTimeMillis(), List.of(), List.of(), false,
                    warnings), Map.of(), false);
        }
    }

    private Snapshot build(List<String> warnings) {
        ConfigurableListableBeanFactory beanFactory = configurableBeanFactory();
        List<BeanCandidate> found = new ArrayList<>();
        int[] skippedUnknownType = {0};
        for (String name : beanNames(beanFactory)) {
            try {
                BeanCandidate candidate = candidate(name, beanFactory);
                if (candidate == null) {
                    // Framework/infrastructure beans are expected noise;
                    // only unknown types are worth counting.
                    continue;
                }
                found.add(candidate);
            } catch (UnknownBeanTypeException ex) {
                skippedUnknownType[0]++;
            } catch (Throwable ex) {
                warn(warnings, "Bean '" + name + "' could not be inspected ("
                        + ex.getClass().getSimpleName() + ") and was skipped.");
            }
        }
        if (skippedUnknownType[0] > 0) {
            warn(warnings, skippedUnknownType[0]
                    + " bean(s) were skipped because Spring could not "
                    + "determine their type without creating them.");
        }

        found.sort(Comparator
                .comparingInt((BeanCandidate c) -> BeanTypes.layerPriority(c.layer()))
                .thenComparing(BeanCandidate::name));
        int maxBeans = properties.graph().maxBeans();
        boolean truncated = found.size() > maxBeans;
        List<BeanCandidate> included = truncated
                ? found.subList(0, maxBeans) : found;
        if (truncated) {
            warn(warnings, "This application has " + found.size()
                    + " application beans; only the first " + maxBeans
                    + " (controllers, repositories and services first) are shown. "
                    + "Raise apiscope.graph.max-beans to see more.");
        }

        Map<String, BeanCandidate> byName = new LinkedHashMap<>();
        for (BeanCandidate candidate : included) byName.put(candidate.name(), candidate);

        Map<String, List<BeanGraphResponse.EndpointRef>> endpoints =
                LocalEndpoints.byController(endpointRepository, environment, warnings);
        List<BeanGraphResponse.Node> nodes = new ArrayList<>();
        for (BeanCandidate candidate : included) {
            Class<?> type = candidate.type();
            nodes.add(new BeanGraphResponse.Node(
                    candidate.name(),
                    type.getSimpleName(),
                    type.getName(),
                    type.getPackageName(),
                    candidate.layer(),
                    BeanTypes.CONTROLLER.equals(candidate.layer())
                            ? LocalEndpoints.forController(endpoints, type)
                            : List.of()));
        }

        List<BeanGraphResponse.Edge> edges = BeanEdgeResolver.resolve(
                byName, beanFactory, warning -> warn(warnings, warning));

        BeanGraphResponse graph = new BeanGraphResponse(
                System.currentTimeMillis(), nodes, edges, truncated, warnings);
        // Before the endpoint scan finishes (or when endpoint linking
        // failed) controller nodes have no endpoints yet: do not cache,
        // so the next request recomputes with the scanned endpoints.
        boolean transientState = !scanCompleted()
                || warnings.stream().anyMatch(warning ->
                        warning.startsWith("Endpoints could not be linked"));
        return new Snapshot(graph, Map.copyOf(byName), !transientState);
    }

    private boolean scanCompleted() {
        try {
            return endpointRepository == null
                    || endpointRepository.scanCompleted();
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Signals "type unknown without instantiating" — counted, not warned per bean. */
    private static final class UnknownBeanTypeException extends RuntimeException {}

    /**
     * One candidate, or null when the bean is framework/infrastructure
     * noise that should be silently excluded.
     */
    private BeanCandidate candidate(String name,
                                    ConfigurableListableBeanFactory beanFactory) {
        if (name.startsWith("scopedTarget.")) return null;
        if (beanFactory != null && beanFactory.containsBeanDefinition(name)) {
            BeanDefinition definition = beanFactory.getBeanDefinition(name);
            if (definition.getRole() != BeanDefinition.ROLE_APPLICATION) return null;
            if (definition.isAbstract()) return null;
            String beanClassName = definition.getBeanClassName();
            if (beanClassName != null && beanClassName.contains("ScopedProxy")) {
                return null;
            }
        }
        Class<?> type;
        try {
            // allowFactoryBeanInit=false: never create a bean just to
            // draw the graph.
            type = ((ListableBeanFactory) context).getType(name, false);
        } catch (Throwable ex) {
            throw new UnknownBeanTypeException();
        }
        if (type == null) throw new UnknownBeanTypeException();
        Class<?> unwrapped = BeanTypes.unwrap(type);
        if (unwrapped == null || BeanTypes.isFramework(unwrapped)) return null;
        return new BeanCandidate(name, unwrapped, BeanTypes.layerOf(unwrapped));
    }

    private String[] beanNames(ConfigurableListableBeanFactory beanFactory) {
        try {
            if (beanFactory == null) {
                return ((ListableBeanFactory) context).getBeanDefinitionNames();
            }
            // Definitions plus manually registered singletons (which have
            // no definition), de-duplicated in registration order.
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            java.util.Collections.addAll(names, beanFactory.getBeanDefinitionNames());
            java.util.Collections.addAll(names, beanFactory.getSingletonNames());
            return names.toArray(String[]::new);
        } catch (Throwable ex) {
            return new String[0];
        }
    }

    private ConfigurableListableBeanFactory configurableBeanFactory() {
        try {
            if (context instanceof ConfigurableApplicationContext configurable) {
                return configurable.getBeanFactory();
            }
            if (context.getAutowireCapableBeanFactory()
                    instanceof ConfigurableListableBeanFactory factory) {
                return factory;
            }
        } catch (Throwable ignored) {
            // Fall back to the ListableBeanFactory view of the context.
        }
        return null;
    }

    private static void warn(List<String> warnings, String warning) {
        if (warnings.size() < MAX_WARNINGS) warnings.add(warning);
    }
}
