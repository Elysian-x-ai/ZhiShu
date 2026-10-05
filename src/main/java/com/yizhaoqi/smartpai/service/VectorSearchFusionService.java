package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Combines semantic and keyword candidates without leaking provider-specific types. */
@Service
public class VectorSearchFusionService {
    private static final double RRF_K = 60.0d;

    public List<VectorSearchResult> fuse(List<VectorSearchResult> semantic,
                                         List<VectorSearchResult> keyword,
                                         int topK) {
        Map<String, Candidate> candidates = new HashMap<>();
        add(candidates, semantic, "SEMANTIC");
        add(candidates, keyword, "KEYWORD");
        return candidates.values().stream()
                .sorted(Comparator.comparingDouble(Candidate::score).reversed()
                        .thenComparing(candidate -> candidate.result().id()))
                .limit(topK)
                .map(candidate -> {
                    VectorSearchResult result = candidate.result();
                    String mode = candidate.semanticRank() >= 0 && candidate.keywordRank() >= 0
                            ? "HYBRID" : candidate.mode();
                    return new VectorSearchResult(result.id(), result.fileMd5(), result.chunkId(), result.textContent(),
                            candidate.score(), result.userId(), result.orgTag(), result.isPublic(), result.pageNumber(),
                            result.anchorText(), mode);
                })
                .toList();
    }

    private void add(Map<String, Candidate> candidates, List<VectorSearchResult> results, String mode) {
        if (results == null) return;
        for (int index = 0; index < results.size(); index++) {
            VectorSearchResult result = results.get(index);
            String key = result.id() == null || result.id().isBlank()
                    ? result.fileMd5() + ":" + result.chunkId() : result.id();
            Candidate current = candidates.get(key);
            if (current == null) {
                candidates.put(key, new Candidate(result, 1.0d / (RRF_K + index + 1),
                        "SEMANTIC".equals(mode) ? index : -1, "KEYWORD".equals(mode) ? index : -1, mode));
            } else {
                candidates.put(key, current.merge(result, 1.0d / (RRF_K + index + 1), mode, index));
            }
        }
    }

    private record Candidate(VectorSearchResult result, double score, int semanticRank, int keywordRank,
                             String mode) {
        Candidate merge(VectorSearchResult next, double additional, String nextMode, int rank) {
            VectorSearchResult preferred = "SEMANTIC".equals(nextMode) ? next : result;
            return new Candidate(preferred, score + additional,
                    semanticRank >= 0 ? semanticRank : ("SEMANTIC".equals(nextMode) ? rank : -1),
                    keywordRank >= 0 ? keywordRank : ("KEYWORD".equals(nextMode) ? rank : -1),
                    semanticRank >= 0 || "SEMANTIC".equals(nextMode) ? "SEMANTIC" : mode);
        }
    }
}
