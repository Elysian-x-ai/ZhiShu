package com.yizhaoqi.smartpai.vector;


import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public class MilvusVectorStore implements VectorStore {
    private static final String BASE_COLLECTION = "knowledge_base";
    private static final String DEFAULT_MODEL_VERSION = "default";
    private static final String MATCH_NONE_FILTER = "(isPublic == true && isPublic == false)";

    private final MilvusOperations operations;
    private final int dimension;
    private final String metricType;
    private final boolean modelVersionConfigured;
    private volatile String activeModelVersion;

    public MilvusVectorStore(MilvusOperations operations, int dimension, String metricType) {
        this(operations, dimension, metricType, "default");
    }

    public MilvusVectorStore(MilvusOperations operations, int dimension, String metricType, String activeModelVersion) {
        this.operations = Objects.requireNonNull(operations, "operations");
        if (dimension <= 0) {
            throw new IllegalArgumentException("Milvus dimension must be greater than zero");
        }
        this.dimension = dimension;
        this.metricType = metricType == null || metricType.isBlank() ? "COSINE" : metricType.trim().toUpperCase(Locale.ROOT);
        this.activeModelVersion = activeModelVersion == null || activeModelVersion.isBlank()
                ? DEFAULT_MODEL_VERSION : activeModelVersion.trim();
        this.modelVersionConfigured = !DEFAULT_MODEL_VERSION.equalsIgnoreCase(this.activeModelVersion);
    }

    public static String collectionName(String modelVersion, int dimension) {
        if (modelVersion == null || modelVersion.isBlank()) {
            modelVersion = "default";
        }
        String normalized = modelVersion.trim().replaceAll("[^A-Za-z0-9_]+", "_");
        return BASE_COLLECTION + "__" + normalized + "__" + dimension;
    }

    @Override
    public void upsertBatch(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        records.forEach(this::validateDimension);
        // The active embedding model determines the collection used by subsequent reads.
        // This keeps the common upload-then-search path aligned while allowing an explicit
        // model-version override at construction time for migrations and cold starts.
        if (!modelVersionConfigured) {
            this.activeModelVersion = records.get(0).modelVersion();
        }
        records.stream().collect(java.util.stream.Collectors.groupingBy(record -> collectionName(record.modelVersion(), dimension)))
                .forEach((collection, grouped) -> {
                    operations.ensureCollection(collection, dimension, metricType);
                    operations.upsert(collection, grouped);
                });
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchQuery query) {
        if (query == null || query.queryVector().isEmpty()) {
            return List.of();
        }
        if (query.queryVector().size() != dimension) {
            throw new IllegalArgumentException("Milvus query vector dimension mismatch: expected " + dimension);
        }
        String collection = activeCollection();
        return operations.search(collection, query, buildFilterExpression(query));
    }

    @Override
    public void deleteByFile(String fileMd5) {
        operations.deleteByFile(activeCollection(), fileMd5);
    }

    @Override
    public void deleteByFileAndUser(String fileMd5, String userId) {
        operations.deleteByFileAndUser(activeCollection(), fileMd5, userId);
    }

    @Override
    public long countByFile(String fileMd5) {
        return operations.countByFile(activeCollection(), fileMd5);
    }

    @Override
    public VectorStoreHealth health() {
        try {
            return operations.isHealthy()
                    ? VectorStoreHealth.healthy("Milvus is reachable")
                    : VectorStoreHealth.unavailable("Milvus is unavailable");
        } catch (Exception exception) {
            return VectorStoreHealth.unavailable("Milvus health check failed: " + exception.getMessage());
        }
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return new VectorStoreCapabilities(true, false, false, true);
    }

    private void validateDimension(VectorRecord record) {
        if (record.dimension() != dimension || record.vector().length != dimension) {
            throw new IllegalArgumentException("Milvus vector dimension mismatch: expected " + dimension);
        }
    }

    private String activeCollection() {
        if (!modelVersionConfigured && DEFAULT_MODEL_VERSION.equalsIgnoreCase(activeModelVersion)) {
            throw new IllegalStateException(
                    "Milvus active model version is not configured; set milvus.model-version to the embedding model version");
        }
        return collectionName(activeModelVersion, dimension);
    }

    static String buildFilterExpression(VectorSearchQuery query) {
        List<String> filters = new ArrayList<>();
        if (query.userId() != null && !query.userId().isBlank()) {
            filters.add("userId == '" + escape(query.userId()) + "'");
        }
        query.orgTags().forEach(tag -> filters.add("orgTag == '" + escape(tag) + "'"));
        if (query.includePublic()) {
            filters.add("isPublic == true");
        }
        if (filters.isEmpty()) {
            return MATCH_NONE_FILTER;
        }
        return "(" + String.join(" || ", filters) + ")";
    }

    private static String escape(String value) {
        return value.replace("'", "\\'");
    }
}
