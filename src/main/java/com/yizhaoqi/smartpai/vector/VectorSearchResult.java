package com.yizhaoqi.smartpai.vector;

public record VectorSearchResult(
        String id,
        String fileMd5,
        int chunkId,
        String textContent,
        double score,
        String userId,
        String orgTag,
        boolean isPublic,
        Integer pageNumber,
        String anchorText,
        String retrievalMode
) {
}
