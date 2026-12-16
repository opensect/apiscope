package com.apiscope.core.ingestor;

import com.apiscope.core.peers.ServiceNames;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.springframework.ai.document.Document;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Converts scanned endpoints to embeddable documents: deterministic IDs
 * (stable across restarts/reindexes, so re-ingesting replaces instead of
 * duplicating) and a fingerprint of the exact document set (used to prove
 * a persisted store is already up to date).
 */
final class EndpointDocuments {

    private EndpointDocuments() {}

    /**
     * Documents for ingestion with near-duplicates collapsed: endpoints
     * with the same service, method+path and input signature (params,
     * body type/fields) produce one canonical document instead of wasting
     * embedding/context slots. The same method+path from two different
     * services is never collapsed, and the Explorer always shows every
     * scanned endpoint regardless.
     */
    static List<Document> toDocuments(List<ApiEndpointMetadata> endpoints) {
        Map<String, Document> bySignature = new LinkedHashMap<>();
        for (ApiEndpointMetadata endpoint : endpoints) {
            bySignature.putIfAbsent(signature(endpoint), toDocument(endpoint));
        }
        return List.copyOf(bySignature.values());
    }

    private static String signature(ApiEndpointMetadata endpoint) {
        return ServiceNames.normalized(endpoint.serviceName())
                + " " + endpoint.httpMethod() + " " + endpoint.path()
                + " " + endpoint.pathParams()
                + " " + endpoint.requiredQueryParams()
                + " " + endpoint.optionalQueryParams()
                + " " + endpoint.requestBodyType()
                + " " + endpoint.requestBodyFields();
    }

    static Document toDocument(ApiEndpointMetadata endpoint) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (endpoint.path() != null) metadata.put("path", endpoint.path());
        if (endpoint.httpMethod() != null) metadata.put("httpMethod", endpoint.httpMethod());
        if (endpoint.controllerName() != null) metadata.put("controller", endpoint.controllerName());
        if (endpoint.controllerPackage() != null) metadata.put("package", endpoint.controllerPackage());
        if (endpoint.methodName() != null) metadata.put("method", endpoint.methodName());
        metadata.put("serviceName", ServiceNames.display(endpoint.serviceName()));
        return new Document(documentId(endpoint), endpoint.toLlmReadableText(), metadata);
    }

    /**
     * Deterministic ID from the endpoint identity, including the
     * normalised service (blank means {@code "local"}), so the same
     * method+path in two services gets two documents.
     */
    static String documentId(ApiEndpointMetadata endpoint) {
        String identity = ServiceNames.normalized(endpoint.serviceName())
                + " " + endpoint.httpMethod() + " " + endpoint.path()
                + " " + endpoint.controllerName() + "#" + endpoint.methodName();
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Fingerprint of the exact document set (IDs + embedded text). */
    static String fingerprint(List<Document> documents) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            documents.stream()
                    .sorted(Comparator.comparing(Document::getId))
                    .forEach(doc -> {
                        digest.update(doc.getId().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) '\n');
                        digest.update(doc.getText().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) '\n');
                    });
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 is guaranteed to exist on every JVM.
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
