package com.yizhaoqi.smartpai.vector;

import java.util.List;

public record VectorSearchQuery(
        List<Float> queryVector,
        String keyword,
        int topK,
        String userId,
        List<String> orgTags,
        boolean includePublic,
        SearchMode mode
) {
    public VectorSearchQuery {
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be greater than zero");
        }
        queryVector = queryVector == null ? List.of() : List.copyOf(queryVector);
        orgTags = orgTags == null ? List.of() : orgTags.stream().filter(tag -> tag != null && !tag.isBlank()).toList();
        mode = mode == null ? SearchMode.HYBRID : mode;
        if (keyword == null) {
            keyword = "";
        }
    }

    public enum SearchMode {
        SEMANTIC,
        KEYWORD,
        HYBRID
    }
}
