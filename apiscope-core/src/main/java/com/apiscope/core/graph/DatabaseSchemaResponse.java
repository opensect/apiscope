package com.apiscope.core.graph;

import java.util.List;

/**
 * Database schema view returned by {@code GET /apiscope/api/graph/database}.
 *
 * <p>Built reflectively from the JPA metamodel, so APIScope needs no JPA
 * dependency: when the host app has no {@code EntityManagerFactory},
 * {@code available} is false, {@code reason} explains why in plain
 * English and {@code tables} is empty — an honest empty state, never an
 * error. {@code linkedEndpoints} are inferred (always
 * {@code inferred=true}): a repository whose generic
 * {@code Repository<Entity, Id>} type matches the entity is walked
 * backwards through the bean graph to the controllers that reach it.</p>
 */
public record DatabaseSchemaResponse(
        boolean available,
        String reason,
        long generatedAtEpochMs,
        List<Table> tables,
        boolean truncated,
        List<String> warnings
) {
    public DatabaseSchemaResponse {
        tables = tables == null ? List.of() : List.copyOf(tables);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** One JPA entity as a table. */
    public record Table(
            String name,
            String entityName,
            String entityClassName,
            List<Column> columns,
            List<Relation> relations,
            List<LinkedEndpoint> linkedEndpoints
    ) {
        public Table {
            columns = columns == null ? List.of() : List.copyOf(columns);
            relations = relations == null ? List.of() : List.copyOf(relations);
            linkedEndpoints = linkedEndpoints == null
                    ? List.of() : List.copyOf(linkedEndpoints);
        }

        Table withLinkedEndpoints(List<LinkedEndpoint> linked) {
            return new Table(name, entityName, entityClassName,
                    columns, relations, linked);
        }
    }

    /**
     * One singular (non-association) attribute. {@code name} is the Java
     * attribute name, {@code columnName} the database column (from
     * {@code @Column} when present, otherwise the attribute name).
     * {@code length} is null when no {@code @Column} declares one.
     */
    public record Column(
            String name,
            String columnName,
            String type,
            boolean id,
            boolean nullable,
            boolean unique,
            Integer length
    ) {}

    /**
     * One association to another entity. {@code kind} is
     * {@code many-to-one}, {@code one-to-many}, {@code many-to-many} or
     * {@code one-to-one}; {@code field} is the Java attribute name.
     */
    public record Relation(
            String field,
            String kind,
            String targetTable,
            String targetEntity
    ) {}

    /** An endpoint inferred to reach this table through a repository. */
    public record LinkedEndpoint(
            String method,
            String path,
            String controller,
            String viaRepository,
            boolean inferred
    ) {}
}
