package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VectorSearchFusionServiceTest {
    private final VectorSearchFusionService service = new VectorSearchFusionService();

    @Test
    void deduplicatesSemanticAndKeywordCandidatesWithCitationFields() {
        VectorSearchResult same = new VectorSearchResult("f:1:m", "f", 1, "text", .8,
                "u", "team", true, 7, "heading", "SEMANTIC");
        VectorSearchResult keywordOnly = new VectorSearchResult("f:2:m", "f2", 2, "other", .7,
                "u", "team", true, 8, "other-heading", "KEYWORD");

        List<VectorSearchResult> results = service.fuse(List.of(same), List.of(same, keywordOnly), 5);

        assertEquals(2, results.size());
        assertEquals("f:1:m", results.get(0).id());
        assertEquals("HYBRID", results.get(0).retrievalMode());
        assertEquals(7, results.get(0).pageNumber());
        assertEquals("heading", results.get(0).anchorText());
    }
}
