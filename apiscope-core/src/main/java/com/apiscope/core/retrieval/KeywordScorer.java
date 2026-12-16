package com.apiscope.core.retrieval;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * In-memory BM25 keyword scorer over endpoint metadata — path segments,
 * method, controller/package, parameter and body-field names, description
 * and types, with field weighting (path/param/field hits count most).
 * This is the exact-match half of hybrid retrieval: a question naming a
 * path segment or parameter must outrank a merely similar description.
 *
 * <p>The index is rebuilt only when the scanned endpoint list changes, so
 * hundreds of endpoints cost one small map rebuild, not per-query work.</p>
 */
@Component
class KeywordScorer {

    private static final double K1 = 1.2;
    private static final double B = 0.75;
    private static final Set<String> STOPWORDS = Set.of(
            "the", "a", "an", "how", "do", "does", "i", "to", "of", "for",
            "in", "on", "is", "are", "what", "which", "show", "me", "give",
            "get", "list", "all", "with", "and", "or", "this", "that", "api");

    private List<ApiEndpointMetadata> indexedEndpoints;
    private List<Map<String, Double>> termFrequencies = List.of();
    private Map<String, Double> inverseDocFrequency = Map.of();
    private double averageDocLength;

    /** Raw BM25 scores per endpoint (only positive scores), best first. */
    synchronized Map<ApiEndpointMetadata, Double> score(
            String query, List<ApiEndpointMetadata> endpoints) {
        ensureIndex(endpoints);
        List<String> terms = tokenize(query);
        Map<ApiEndpointMetadata, Double> scores = new LinkedHashMap<>();
        if (terms.isEmpty() || endpoints.isEmpty()) return scores;
        List<Map.Entry<ApiEndpointMetadata, Double>> ranked = new ArrayList<>();
        for (int i = 0; i < endpoints.size(); i++) {
            double score = bm25(terms, termFrequencies.get(i));
            if (score > 0) ranked.add(Map.entry(endpoints.get(i), score));
        }
        ranked.sort(Map.Entry.<ApiEndpointMetadata, Double>comparingByValue().reversed());
        ranked.forEach(entry -> scores.put(entry.getKey(), entry.getValue()));
        return scores;
    }

    private double bm25(List<String> terms, Map<String, Double> frequencies) {
        double docLength = frequencies.values().stream().mapToDouble(Double::doubleValue).sum();
        double score = 0;
        for (String term : terms) {
            double tf = frequencies.getOrDefault(term, 0.0);
            if (tf == 0) continue;
            double idf = inverseDocFrequency.getOrDefault(term, 0.0);
            double denominator = tf + K1 * (1 - B + B * docLength
                    / Math.max(averageDocLength, 1.0));
            score += idf * tf * (K1 + 1) / denominator;
        }
        return score;
    }

    private void ensureIndex(List<ApiEndpointMetadata> endpoints) {
        if (endpoints == indexedEndpoints) return;
        List<Map<String, Double>> frequencies = new ArrayList<>();
        Map<String, Integer> documentFrequency = new HashMap<>();
        double totalLength = 0;
        for (ApiEndpointMetadata endpoint : endpoints) {
            Map<String, Double> doc = documentTerms(endpoint);
            frequencies.add(doc);
            totalLength += doc.values().stream().mapToDouble(Double::doubleValue).sum();
            doc.keySet().forEach(term -> documentFrequency.merge(term, 1, Integer::sum));
        }
        int n = endpoints.size();
        Map<String, Double> idf = new HashMap<>();
        documentFrequency.forEach((term, df) ->
                idf.put(term, Math.log(1 + (n - df + 0.5) / (df + 0.5))));
        this.termFrequencies = frequencies;
        this.inverseDocFrequency = idf;
        this.averageDocLength = n == 0 ? 0 : totalLength / n;
        this.indexedEndpoints = endpoints;
    }

    /** Weighted terms for one endpoint: path/params/fields weigh most. */
    private Map<String, Double> documentTerms(ApiEndpointMetadata endpoint) {
        Map<String, Double> terms = new HashMap<>();
        addTerms(terms, endpoint.path(), 3.0);
        addTerms(terms, endpoint.httpMethod(), 2.0);
        endpoint.pathParams().forEach(name -> addTerms(terms, name, 3.0));
        endpoint.requiredQueryParams().forEach(name -> addTerms(terms, name, 3.0));
        endpoint.optionalQueryParams().forEach(name -> addTerms(terms, name, 2.0));
        endpoint.requestBodyFields().forEach(field -> {
            addTerms(terms, field.name(), 3.0);
            field.fields().forEach(child -> addTerms(terms, child.name(), 2.0));
        });
        addTerms(terms, endpoint.controllerName(), 2.0);
        addTerms(terms, endpoint.controllerPackage(), 1.0);
        addTerms(terms, endpoint.methodName(), 2.0);
        addTerms(terms, endpoint.description(), 1.0);
        addTerms(terms, endpoint.requestBodyType(), 1.0);
        addTerms(terms, endpoint.responseType(), 1.0);
        return terms;
    }

    private void addTerms(Map<String, Double> terms, String text, double weight) {
        tokenize(text).forEach(term -> terms.merge(term, weight, Double::sum));
    }

    /** Lowercase tokens with camelCase splitting and light stemming. */
    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) return List.of();
        String spaced = text.replaceAll("([a-z0-9])([A-Z])", "$1 $2");
        List<String> tokens = new ArrayList<>();
        for (String raw : spaced.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            // Check stopwords before and after stemming so "APIs" (stemmed
            // to the stopword "api") is dropped like "api" itself.
            String stemmed = stem(raw);
            if (raw.length() < 2 || STOPWORDS.contains(raw)
                    || STOPWORDS.contains(stemmed)) continue;
            tokens.add(stemmed);
        }
        return tokens;
    }

    private static String stem(String token) {
        if (token.endsWith("ies") && token.length() > 4) {
            return token.substring(0, token.length() - 3) + "y";
        }
        if (token.endsWith("s") && token.length() > 3
                && !token.endsWith("ss") && !token.endsWith("us")) {
            return token.substring(0, token.length() - 1);
        }
        return token;
    }
}
