package com.yizhaoqi.smartpai.vector;

import java.util.List;

public interface VectorStore {
    void upsertBatch(List<VectorRecord> records);

    List<VectorSearchResult> search(VectorSearchQuery query);

    void deleteByFile(String fileMd5);

    void deleteByFileAndUser(String fileMd5, String userId);

    long countByFile(String fileMd5);

    VectorStoreHealth health();

    VectorStoreCapabilities capabilities();

    default VectorStoreStats stats() {
        return VectorStoreStats.empty();
    }
}
