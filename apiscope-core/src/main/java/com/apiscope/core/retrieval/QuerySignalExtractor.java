package com.apiscope.core.retrieval;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts metadata signals from a question — an HTTP method mention, a
 * {@code /path} fragment, controller names present in the index — used to
 * boost matching endpoints during reranking. Signals only ever boost;
 * nothing is hard-filtered away, so an ambiguous question cannot hide the
 * right endpoint.
 */
@Component
class QuerySignalExtractor {

    private static final Pattern PATH_FRAGMENT =
            Pattern.compile("(/[A-Za-z0-9_\\-{}]+(?:/[A-Za-z0-9_\\-{}]+)*)");
    private static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    record Signals(String method, String pathFragment, Set<String> controllerNames) {}

    Signals extract(String question, List<ApiEndpointMetadata> endpoints) {
        if (question == null) return new Signals(null, null, Set.of());
        return new Signals(method(question), pathFragment(question),
                controllerNames(question, endpoints));
    }

    /** Uppercase method token, or a method word next to endpoint/api/route. */
    private String method(String question) {
        for (String token : question.split("[^A-Za-z]+")) {
            if (METHODS.contains(token)) return token;
        }
        Matcher matcher = Pattern.compile(
                        "\\b(get|post|put|patch|delete|head|options)\\s+(endpoint|api|route|request)\\b",
                        Pattern.CASE_INSENSITIVE)
                .matcher(question);
        return matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : null;
    }

    private String pathFragment(String question) {
        Matcher matcher = PATH_FRAGMENT.matcher(question);
        String best = null;
        while (matcher.find()) {
            String fragment = matcher.group(1);
            if (fragment.length() > 1
                    && (best == null || fragment.length() > best.length())) {
                best = fragment;
            }
        }
        return best;
    }

    /** Controller names (with or without the Controller suffix) named in the question. */
    private Set<String> controllerNames(String question,
                                        List<ApiEndpointMetadata> endpoints) {
        String lower = question.toLowerCase(Locale.ROOT);
        Set<String> names = new HashSet<>();
        for (ApiEndpointMetadata endpoint : endpoints) {
            String controller = endpoint.controllerName();
            if (controller == null) continue;
            String base = controller.replaceAll("(?i)controller$", "");
            if (base.length() >= 3 && lower.contains(base.toLowerCase(Locale.ROOT))) {
                names.add(controller);
            }
        }
        return names;
    }
}
