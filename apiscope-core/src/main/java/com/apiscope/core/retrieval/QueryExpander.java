package com.apiscope.core.retrieval;

import com.apiscope.core.model.ChatRequest;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Expands a follow-up question with endpoint/entity terms from recent
 * conversation turns, for retrieval only (the LLM still sees the original
 * question). Extracts cited endpoints ({@code [GET] /api/...}), path
 * fragments and method mentions from the last few turns, so "what about
 * its delete endpoint?" still retrieves the entity being discussed.
 */
@Component
public class QueryExpander {

    private static final int MAX_TURNS = 6;
    private static final Pattern CITED_ENDPOINT =
            Pattern.compile("\\[(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)]\\s*(/\\S+)");
    private static final Pattern PATH_FRAGMENT =
            Pattern.compile("(/[A-Za-z0-9_\\-{}]+(?:/[A-Za-z0-9_\\-{}]+)*)");

    public String expand(String question, List<ChatRequest.HistoryMessage> history) {
        if (history == null || history.isEmpty()) return question;
        Set<String> extra = new LinkedHashSet<>();
        List<ChatRequest.HistoryMessage> recent =
                history.subList(Math.max(0, history.size() - MAX_TURNS), history.size());
        for (ChatRequest.HistoryMessage turn : recent) {
            if (turn == null || turn.content() == null) continue;
            Matcher cited = CITED_ENDPOINT.matcher(turn.content());
            while (cited.find()) {
                extra.add(cited.group(1));
                extra.add(cited.group(2));
            }
            Matcher paths = PATH_FRAGMENT.matcher(turn.content());
            while (paths.find()) {
                if (paths.group(1).length() > 1) extra.add(paths.group(1));
            }
        }
        if (extra.isEmpty()) return question;
        return question + " " + String.join(" ", extra);
    }
}
