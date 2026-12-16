package com.apiscope.core.graph;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Reads tables, columns and relations out of a JPA metamodel using
 * reflection only — APIScope has no JPA compile dependency, so
 * {@code jakarta.persistence.*} types are never imported and every
 * metamodel call is by method name. That also makes the extraction
 * testable with plain fake metamodel objects.
 *
 * <p>Table names come from {@code @Table(name=...)} when present,
 * column names/uniqueness/length from {@code @Column}; both are read
 * reflectively from the entity class. A broken entity produces a
 * warning and is skipped; the rest of the schema still shows.</p>
 */
final class JpaMetamodelExtractor {

    private JpaMetamodelExtractor() {}

    record Result(List<DatabaseSchemaResponse.Table> tables, boolean truncated) {}

    /** Entity identity gathered in the first pass (for relation targets). */
    private record EntityInfo(String entityName, Class<?> javaType, String tableName) {}

    static Result extract(Object metamodel, int maxTables, Consumer<String> warn) {
        List<Object> entities = new ArrayList<>();
        Object rawEntities = invoke(metamodel, "getEntities");
        if (rawEntities instanceof Collection<?> collection) {
            entities.addAll(collection);
        }
        // First pass: identity of every entity, so relations can name
        // their target table even when that table is truncated away.
        Map<Object, EntityInfo> infos = new LinkedHashMap<>();
        Map<String, EntityInfo> byClassName = new LinkedHashMap<>();
        for (Object entity : entities) {
            try {
                EntityInfo info = identify(entity);
                infos.put(entity, info);
                if (info.javaType() != null) {
                    byClassName.put(info.javaType().getName(), info);
                }
            } catch (Throwable ex) {
                warn.accept("One JPA entity could not be read ("
                        + ex.getClass().getSimpleName() + ") and was skipped.");
            }
        }
        List<Map.Entry<Object, EntityInfo>> sorted = new ArrayList<>(infos.entrySet());
        sorted.sort(Comparator.comparing(entry -> entry.getValue().tableName()));
        boolean truncated = sorted.size() > maxTables;
        if (truncated) {
            warn.accept("This application has " + sorted.size()
                    + " JPA entities; only the first " + maxTables
                    + " tables are shown. Raise apiscope.graph.max-nodes "
                    + "to see more.");
            sorted = sorted.subList(0, maxTables);
        }
        List<DatabaseSchemaResponse.Table> tables = new ArrayList<>();
        for (Map.Entry<Object, EntityInfo> entry : sorted) {
            try {
                tables.add(table(entry.getKey(), entry.getValue(), byClassName));
            } catch (Throwable ex) {
                warn.accept("Table '" + entry.getValue().tableName()
                        + "' could not be read fully ("
                        + ex.getClass().getSimpleName() + ") and was skipped.");
            }
        }
        return new Result(List.copyOf(tables), truncated);
    }

    private static EntityInfo identify(Object entity) {
        String entityName = asString(invoke(entity, "getName"));
        Class<?> javaType = asClass(invoke(entity, "getJavaType"));
        String tableName = tableNameOf(javaType);
        if (tableName == null || tableName.isBlank()) tableName = entityName;
        if (tableName == null || tableName.isBlank()) {
            tableName = javaType == null ? "unknown" : javaType.getSimpleName();
        }
        if (entityName == null || entityName.isBlank()) {
            entityName = javaType == null ? tableName : javaType.getSimpleName();
        }
        return new EntityInfo(entityName, javaType, tableName);
    }

    private static DatabaseSchemaResponse.Table table(
            Object entity, EntityInfo info, Map<String, EntityInfo> byClassName) {
        List<DatabaseSchemaResponse.Column> columns = new ArrayList<>();
        List<DatabaseSchemaResponse.Relation> relations = new ArrayList<>();
        Object rawAttributes = invoke(entity, "getAttributes");
        if (rawAttributes instanceof Collection<?> attributes) {
            for (Object attribute : attributes) {
                try {
                    addAttribute(attribute, info, byClassName, columns, relations);
                } catch (Throwable ignored) {
                    // One unreadable attribute must not lose the table.
                }
            }
        }
        columns.sort(Comparator
                .comparing((DatabaseSchemaResponse.Column c) -> !c.id())
                .thenComparing(DatabaseSchemaResponse.Column::name));
        relations.sort(Comparator.comparing(DatabaseSchemaResponse.Relation::field));
        return new DatabaseSchemaResponse.Table(
                info.tableName(), info.entityName(),
                info.javaType() == null ? null : info.javaType().getName(),
                columns, relations, List.of());
    }

    private static void addAttribute(Object attribute, EntityInfo owner,
                                     Map<String, EntityInfo> byClassName,
                                     List<DatabaseSchemaResponse.Column> columns,
                                     List<DatabaseSchemaResponse.Relation> relations) {
        String name = asString(invoke(attribute, "getName"));
        if (name == null) return;
        String attributeType = asString(invoke(attribute, "getPersistentAttributeType"));
        boolean association = Boolean.TRUE.equals(invoke(attribute, "isAssociation"))
                || isAssociationType(attributeType);
        boolean collection = Boolean.TRUE.equals(invoke(attribute, "isCollection"));

        if (association) {
            Class<?> targetType = collection
                    ? elementJavaType(attribute)
                    : asClass(invoke(attribute, "getJavaType"));
            EntityInfo target = targetType == null
                    ? null : byClassName.get(targetType.getName());
            relations.add(new DatabaseSchemaResponse.Relation(
                    name,
                    relationKind(attributeType, attribute, owner.javaType(), name),
                    target != null ? target.tableName()
                            : targetType == null ? null : targetType.getSimpleName(),
                    target != null ? target.entityName()
                            : targetType == null ? null : targetType.getSimpleName()));
            return;
        }

        if ("ELEMENT_COLLECTION".equals(attributeType)) {
            Class<?> element = elementJavaType(attribute);
            columns.add(new DatabaseSchemaResponse.Column(name, name,
                    "collection of " + (element == null ? "?" : element.getSimpleName()),
                    false, true, false, null));
            return;
        }

        Class<?> javaType = asClass(invoke(attribute, "getJavaType"));
        Annotation column = annotationOnMember(owner.javaType(), name,
                "jakarta.persistence.Column", "javax.persistence.Column");
        String columnName = annotationString(column, "name");
        boolean unique = Boolean.TRUE.equals(annotationValue(column, "unique"));
        Integer length = column == null ? null
                : asInteger(annotationValue(column, "length"));
        boolean columnNullable = !Boolean.FALSE.equals(
                annotationValue(column, "nullable"));
        Object optional = invoke(attribute, "isOptional");
        boolean nullable = columnNullable
                && !Boolean.FALSE.equals(optional);
        boolean id = Boolean.TRUE.equals(invoke(attribute, "isId"));
        columns.add(new DatabaseSchemaResponse.Column(
                name,
                columnName == null || columnName.isBlank() ? name : columnName,
                javaType == null ? "?" : javaType.getSimpleName(),
                id, id ? false : nullable, unique, length));
    }

    private static boolean isAssociationType(String attributeType) {
        return "MANY_TO_ONE".equals(attributeType)
                || "ONE_TO_MANY".equals(attributeType)
                || "MANY_TO_MANY".equals(attributeType)
                || "ONE_TO_ONE".equals(attributeType);
    }

    private static String relationKind(String attributeType, Object attribute,
                                       Class<?> ownerType, String fieldName) {
        String fromType = switch (attributeType == null ? "" : attributeType) {
            case "MANY_TO_ONE" -> "many-to-one";
            case "ONE_TO_MANY" -> "one-to-many";
            case "MANY_TO_MANY" -> "many-to-many";
            case "ONE_TO_ONE" -> "one-to-one";
            default -> null;
        };
        if (fromType != null) return fromType;
        // Fall back to the mapping annotation on the field/getter.
        AnnotatedElement member = memberOf(ownerType, fieldName);
        if (member != null) {
            for (String annotationName : BeanTypes.annotationNames(member)) {
                String simple = annotationName.substring(
                        annotationName.lastIndexOf('.') + 1);
                String kind = switch (simple) {
                    case "ManyToOne" -> "many-to-one";
                    case "OneToMany" -> "one-to-many";
                    case "ManyToMany" -> "many-to-many";
                    case "OneToOne" -> "one-to-one";
                    default -> null;
                };
                if (kind != null) return kind;
            }
        }
        return "association";
    }

    private static Class<?> elementJavaType(Object attribute) {
        Object elementType = invoke(attribute, "getElementType");
        return elementType == null ? null : asClass(invoke(elementType, "getJavaType"));
    }

    private static String tableNameOf(Class<?> javaType) {
        for (Class<?> current = javaType; current != null && current != Object.class;
             current = current.getSuperclass()) {
            Annotation table = findAnnotation(current,
                    "jakarta.persistence.Table", "javax.persistence.Table");
            String name = annotationString(table, "name");
            if (name != null && !name.isBlank()) return name;
        }
        return null;
    }

    /** {@code @Column} (or similar) on the field or getter for an attribute. */
    private static Annotation annotationOnMember(Class<?> ownerType, String attributeName,
                                                 String... annotationNames) {
        AnnotatedElement member = memberOf(ownerType, attributeName);
        return member == null ? null : findAnnotation(member, annotationNames);
    }

    private static AnnotatedElement memberOf(Class<?> ownerType, String attributeName) {
        if (ownerType == null || attributeName == null) return null;
        String capitalised = attributeName.isEmpty() ? attributeName
                : Character.toUpperCase(attributeName.charAt(0))
                        + attributeName.substring(1);
        for (Class<?> current = ownerType; current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(attributeName);
                return field;
            } catch (Throwable ignored) {
                // Try the getter, then the superclass.
            }
            for (String getter : List.of("get" + capitalised, "is" + capitalised)) {
                try {
                    Method method = current.getDeclaredMethod(getter);
                    return method;
                } catch (Throwable ignored) {
                    // Keep looking.
                }
            }
        }
        return null;
    }

    private static Annotation findAnnotation(AnnotatedElement element,
                                             String... annotationNames) {
        if (element == null) return null;
        try {
            for (Annotation annotation : element.getDeclaredAnnotations()) {
                String name = annotation.annotationType().getName();
                for (String wanted : annotationNames) {
                    if (wanted.equals(name)) return annotation;
                }
            }
        } catch (Throwable ignored) {
            // Annotation class missing: treat as absent.
        }
        return null;
    }

    private static Object annotationValue(Annotation annotation, String attribute) {
        if (annotation == null) return null;
        try {
            return annotation.annotationType().getMethod(attribute).invoke(annotation);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String annotationString(Annotation annotation, String attribute) {
        Object value = annotationValue(annotation, attribute);
        return value instanceof String text ? text : null;
    }

    /** Reflective no-arg call by name; null when absent or failing. */
    private static Object invoke(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(methodName);
            method.trySetAccessible();
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Class<?> asClass(Object value) {
        return value instanceof Class<?> clazz ? clazz : null;
    }

    private static Integer asInteger(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }
}
