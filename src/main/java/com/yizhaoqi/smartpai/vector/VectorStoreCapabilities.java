package com.yizhaoqi.smartpai.vector;

public record VectorStoreCapabilities(
        boolean semanticSearch,
        boolean keywordSearch,
        boolean hybridSearch,
        boolean scalarFiltering
) {
}
