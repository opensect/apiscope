package com.apiscope.core.graph;

/**
 * One application bean that survived filtering, with its unwrapped type
 * (proxy target/interface) and classified layer. Internal working type
 * shared by the bean-graph builder and the database-schema linker.
 */
record BeanCandidate(String name, Class<?> type, String layer) {}
