package com.apiscope.core.retrieval;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.peers.ServiceNames;
import com.apiscope.core.port.VectorStorePort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hybrid retrieval for chat: BM25 keyword scoring over scanned metadata +
 * vector similarity, fused with reciprocal rank fusion, then a transparent
 * rule-based rerank (metadata signals, exact param/field names, document
 * completeness). Candidates below {@code apiscope.retrieval.min-score} are
 * dropped, duplicates of the same service+method+path collapse to one
 * (the same method+path from two services stays two candidates), and the
 * best {@code apiscope.top-k} endpoints become LLM context + sources.
 *
 * <p>Works with no vector store at all (keyword-only) and with no scanned
 * endpoints (vector-only), and never throws into the chat path.</p>
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);
    private static final Pattern DOC_IDENTITY =
            Pattern.compile("Endpoint\\s*:\\s*\\[(\\w+)]\\s*(\\S+)");
    private static final Pattern DOC_SERVICE =
            Pattern.compile("(?m)^Service\\s*:\\s*(.+)$");
    private static final double UNKNOWN_VECTOR_RELEVANCE = 0.6;

    private final EndpointRepository endpointRepository;
    private final ObjectProvider<VectorStorePort> vectorStoreProvider;
    private final ApiScopeProperties properties;
    private final KeywordScorer keywordScorer;
    private final QuerySignalExtractor signalExtractor;

    @Autowired
    public RetrievalService(EndpointRepository endpointRepository,
                            ObjectProvider<VectorStorePort> vectorStoreProvider,
                            ApiScopeProperties properties,
                            KeywordScorer keywordScorer,
                            QuerySignalExtractor signalExtractor) {
        this.endpointRepository = endpointRepository;
        this.vectorStoreProvider = vectorStoreProvider;
        this.properties = properties;
        this.keywordScorer = keywordScorer;
        this.signalExtractor = signalExtractor;
    }

    /** Convenience for tests/manual wiring with default components. */
    public RetrievalService(EndpointRepository endpointRepository,
                            ObjectProvider<VectorStorePort> vectorStoreProvider,
                            ApiScopeProperties properties) {
        this(endpointRepository, vectorStoreProvider, properties,
                new KeywordScorer(), new QuerySignalExtractor());
    }

    /** Best endpoints for the (already expanded) query, best first. */
    public List<RetrievedEndpoint> retrieve(String query) {
        int pool = properties.retrieval().candidatePoolSize();
        List<ApiEndpointMetadata> endpoints = endpointRepository.getScannedEndpoints();
        Map<String, Candidate> candidates = new LinkedHashMap<>();

        Map<ApiEndpointMetadata, Double> keywordScores =
                keywordScorer.score(query, endpoints);
        List<String> keywordRanking = new ArrayList<>();
        keywordScores.entrySet().stream().limit(pool).forEach(entry -> {
            ApiEndpointMetadata endpoint = entry.getKey();
            String key = key(endpoint.serviceName(),
                    endpoint.httpMethod(), endpoint.path());
            if (!keywordRanking.contains(key)) keywordRanking.add(key);
            Candidate candidate = candidates.computeIfAbsent(key,
                    k -> new Candidate(endpoint, endpoint.toLlmReadableText()));
            // Saturating normalization: a weak absolute BM25 score stays
            // weak instead of becoming 1.0 just for being the best match.
            // Duplicates of one candidate keep the strongest relevance.
            candidate.keywordRelevance = Math.max(candidate.keywordRelevance,
                    entry.getValue() / (entry.getValue() + 3.0));
        });

        List<String> vectorRanking = vectorCandidates(query, pool, endpoints, candidates);

        Map<String, Double> fused = RankFusion.fuse(
                List.of(keywordRanking, vectorRanking));
        QuerySignalExtractor.Signals signals = signalExtractor.extract(query, endpoints);

        List<RetrievedEndpoint> ranked = new ArrayList<>();
        candidates.forEach((key, candidate) -> {
            double score = rerank(query, candidate, fused.getOrDefault(key, 0.0), signals);
            if (score >= properties.retrieval().minScore()) {
                ranked.add(new RetrievedEndpoint(candidate.method(), candidate.path(),
                        candidate.text, score, candidate.service()));
            }
        });
        ranked.sort((a, b) -> Double.compare(b.score(), a.score()));
        List<RetrievedEndpoint> result = dedupe(ranked).stream()
                .limit(properties.topK())
                .toList();
        log.debug("[APIScope] Retrieval: {} candidates, {} kept for query ({} chars)",
                candidates.size(), result.size(), query == null ? 0 : query.length());
        return result;
    }

    /** Vector half: maps documents back to scanned endpoints by metadata. */
    private List<String> vectorCandidates(String query, int pool,
                                          List<ApiEndpointMetadata> endpoints,
                                          Map<String, Candidate> candidates) {
        List<String> ranking = new ArrayList<>();
        VectorStorePort vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore == null) return ranking;
        List<VectorStorePort.RetrievedDocument> documents;
        try {
            documents = vectorStore.findRelevantDocuments(query, pool);
        } catch (RuntimeException ex) {
            log.warn("[APIScope] Vector search failed, keyword-only retrieval: {}",
                    ex.getClass().getSimpleName());
            return ranking;
        }
        Map<String, ApiEndpointMetadata> byKey = new LinkedHashMap<>();
        Map<String, ApiEndpointMetadata> uniqueByMethodPath = new LinkedHashMap<>();
        for (ApiEndpointMetadata endpoint : endpoints) {
            byKey.putIfAbsent(key(endpoint.serviceName(),
                    endpoint.httpMethod(), endpoint.path()), endpoint);
            String methodPath = key(null, endpoint.httpMethod(), endpoint.path());
            // Null marks "not unique": several services share this
            // method+path, so a service-less document cannot be adopted.
            if (uniqueByMethodPath.containsKey(methodPath)) {
                uniqueByMethodPath.put(methodPath, null);
            } else {
                uniqueByMethodPath.put(methodPath, endpoint);
            }
        }
        for (VectorStorePort.RetrievedDocument document : documents) {
            Identity identity = identityOf(document);
            if (identity == null) continue;
            String key = key(identity.service(), identity.method(), identity.path());
            ApiEndpointMetadata endpoint = byKey.get(key);
            if (endpoint == null) {
                // Older documents may carry no service identity; adopt the
                // scanned endpoint only when method+path is unambiguous.
                endpoint = uniqueByMethodPath.get(
                        key(null, identity.method(), identity.path()));
                if (endpoint != null) {
                    key = key(endpoint.serviceName(),
                            endpoint.httpMethod(), endpoint.path());
                }
            }
            if (endpoint == null && !endpoints.isEmpty()) {
                // Vector document for an endpoint that no longer exists
                // (deleted/renamed since indexing): never resurrect it
                // as a candidate. Vector-only mode (no scanned endpoints
                // at all) keeps the document, as before.
                continue;
            }
            if (!ranking.contains(key)) ranking.add(key);
            ApiEndpointMetadata matched = endpoint;
            Candidate candidate = candidates.computeIfAbsent(key,
                    k -> new Candidate(matched, document.text()));
            // Duplicate documents for one endpoint keep the strongest
            // relevance — a later weaker copy must not drag the score down.
            double relevance = document.score() != null
                    ? clamp(document.score()) : UNKNOWN_VECTOR_RELEVANCE;
            candidate.vectorRelevance = Math.max(candidate.vectorRelevance, relevance);
            if (candidate.endpoint == null) {
                candidate.methodOverride = identity.method();
                candidate.pathOverride = identity.path();
                candidate.serviceOverride = identity.service();
            }
        }
        return ranking;
    }

    /** Service/method/path identity of one vector document. */
    private record Identity(String service, String method, String path) {}

    /**
     * Identity from document metadata ({@code serviceName} included),
     * falling back to the {@code Endpoint : [METHOD] /path} and
     * {@code Service : name} lines of the document text.
     */
    private Identity identityOf(VectorStorePort.RetrievedDocument document) {
        String text = document.text() == null ? "" : document.text();
        Map<String, Object> metadata =
                document.metadata() == null ? Map.of() : document.metadata();
        Object method = metadata.get("httpMethod");
        Object path = metadata.get("path");
        Object service = metadata.get("serviceName");
        if (method == null || path == null) {
            Matcher matcher = DOC_IDENTITY.matcher(text);
            if (!matcher.find()) return null;
            method = matcher.group(1);
            path = matcher.group(2);
        }
        if (service == null) {
            Matcher matcher = DOC_SERVICE.matcher(text);
            service = matcher.find() ? matcher.group(1).trim()
                    : ServiceNames.LOCAL;
        }
        return new Identity(service.toString(), method.toString(), path.toString());
    }

    /**
     * Final score: fused rank + strongest relevance signal, plus metadata
     * boosts (exact path fragment, method/controller match, exact
     * param/field name in the question, complete documentation).
     */
    /** Cap on total additive boost, so boosts refine relevance, not replace it. */
    private static final double MAX_BOOST = 0.50;

    private double rerank(String query, Candidate candidate, double fusedScore,
                          QuerySignalExtractor.Signals signals) {
        double relevance = Math.max(candidate.keywordRelevance, candidate.vectorRelevance);
        // Multiplicative: a top rank with near-zero relevance (weak
        // similarity, weak keyword match) must fall below min-score.
        double score = fusedScore * relevance;
        double boost = 0.0;
        ApiEndpointMetadata endpoint = candidate.endpoint;
        if (signals.pathFragment() != null && candidate.path() != null
                && candidate.path().startsWith(signals.pathFragment())) {
            boost += 0.35;
        }
        if (signals.method() != null) {
            boost += signals.method().equalsIgnoreCase(candidate.method()) ? 0.15 : -0.10;
        }
        if (endpoint != null) {
            if (signals.controllerNames().contains(endpoint.controllerName())) boost += 0.15;
            if (exactNameHit(query, endpoint)) boost += 0.20;
            if (!endpoint.requestBodyFields().isEmpty()
                    || endpoint.requestBodyType() == null) {
                boost += 0.03; // documentation completeness
            }
        }
        score += Math.min(boost, MAX_BOOST);
        if (relevance <= 0.0) {
            // Boosts alone must never pass min-score: an endpoint with no
            // keyword or vector relevance is not a match, however many
            // metadata signals fire.
            double minScore = properties.retrieval().minScore();
            score = Math.min(score, Math.max(0.0, minScore - 0.001));
        }
        return clamp(score);
    }

    /**
     * A param/field name appearing as a whole word in the question.
     * Word boundaries matter: {@code id} inside {@code identity} (or
     * {@code user} inside {@code username} when the field is
     * {@code user}) is not an exact-name hit.
     */
    private boolean exactNameHit(String query, ApiEndpointMetadata endpoint) {
        if (query == null) return false;
        List<String> names = new ArrayList<>();
        names.addAll(endpoint.pathParams());
        names.addAll(endpoint.requiredQueryParams());
        names.addAll(endpoint.optionalQueryParams());
        endpoint.requestBodyFields().forEach(field -> names.add(field.name()));
        return names.stream()
                .filter(name -> name != null && name.length() >= 3)
                .anyMatch(name -> Pattern.compile(
                                "(?<![A-Za-z0-9_])" + Pattern.quote(name)
                                        + "(?![A-Za-z0-9_])",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(query).find());
    }

    /** One slot per service+method+path, keeping the best duplicate. */
    private List<RetrievedEndpoint> dedupe(List<RetrievedEndpoint> ranked) {
        Map<String, RetrievedEndpoint> best = new LinkedHashMap<>();
        for (RetrievedEndpoint endpoint : ranked) {
            best.putIfAbsent(key(endpoint.serviceName(),
                    endpoint.method(), endpoint.path()), endpoint);
        }
        return List.copyOf(best.values());
    }

    private String key(String service, String method, String path) {
        return ServiceNames.normalized(service) + "|"
                + (method == null ? "" : method.toUpperCase(Locale.ROOT))
                + " " + path;
    }

    private double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static final class Candidate {
        private final ApiEndpointMetadata endpoint;
        private final String text;
        private double keywordRelevance;
        private double vectorRelevance;
        private String methodOverride;
        private String pathOverride;
        private String serviceOverride;

        private Candidate(ApiEndpointMetadata endpoint, String text) {
            this.endpoint = endpoint;
            this.text = text;
        }

        private String method() {
            return endpoint != null ? endpoint.httpMethod() : methodOverride;
        }

        private String path() {
            return endpoint != null ? endpoint.path() : pathOverride;
        }

        private String service() {
            return endpoint != null
                    ? ServiceNames.display(endpoint.serviceName())
                    : ServiceNames.display(serviceOverride);
        }
    }
}
