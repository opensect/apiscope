package com.apiscope.core.retrieval;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal rank fusion of the keyword and vector rankings. RRF is used
 * because BM25 scores and embedding similarities live on incomparable
 * scales — ranks are the only honest common currency, and an endpoint
 * ranked well by both halves beats one ranked first by only one.
 */
final class RankFusion {

    private static final int RRF_K = 60;

    private RankFusion() {}

    /**
     * Fused score per key, normalized so an endpoint ranked first in every
     * list scores 1.0. Keys are {@code METHOD path} endpoint identities.
     */
    static Map<String, Double> fuse(List<List<String>> rankings) {
        Map<String, Double> fused = new LinkedHashMap<>();
        for (List<String> ranking : rankings) {
            for (int rank = 0; rank < ranking.size(); rank++) {
                fused.merge(ranking.get(rank), 1.0 / (RRF_K + rank + 1), Double::sum);
            }
        }
        double maxPossible = rankings.size() / (double) (RRF_K + 1);
        if (maxPossible > 0) {
            fused.replaceAll((key, score) -> score / maxPossible);
        }
        return fused;
    }
}
