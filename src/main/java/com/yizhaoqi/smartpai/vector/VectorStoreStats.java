package com.yizhaoqi.smartpai.vector;

public record VectorStoreStats(
        long fragmentCount,
        Long deletedFragmentCount,
        Long storeSizeInBytes
) {
    public static VectorStoreStats empty() {
        return new VectorStoreStats(0L, null, null);
    }
}
