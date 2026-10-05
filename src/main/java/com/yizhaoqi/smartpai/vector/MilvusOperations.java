package com.yizhaoqi.smartpai.vector;

import java.util.List;

/** SDK-neutral boundary used by MilvusVectorStore and its tests. */
public interface MilvusOperations {
    void ensureCollection(String collectionName, int dimension, String metricType);

    void upsert(String collectionName, List<VectorRecord> records);

    List<VectorSearchResult> search(String collectionName, VectorSearchQuery query, String filterExpression);

    void deleteByFile(String collectionName, String fileMd5);

    void deleteByFileAndUser(String collectionName, String fileMd5, String userId);

    long countByFile(String collectionName, String fileMd5);

    boolean isHealthy();
}
