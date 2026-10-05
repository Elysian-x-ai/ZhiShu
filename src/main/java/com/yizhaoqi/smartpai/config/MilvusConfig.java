package com.yizhaoqi.smartpai.config;

import com.yizhaoqi.smartpai.vector.MilvusOperations;
import com.yizhaoqi.smartpai.vector.MilvusVectorStore;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.UpsertReq;
import io.milvus.v2.service.vector.request.data.FloatVec;
import io.milvus.v2.service.vector.response.QueryResp;
import io.milvus.v2.service.vector.response.SearchResp;
import com.google.gson.JsonObject;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
public class MilvusConfig {
    @Value("${milvus.enabled:false}")
    private boolean enabled;

    @Value("${milvus.endpoint:http://localhost:19530}")
    private String endpoint;

    @Value("${milvus.token:}")
    private String token;

    @Value("${milvus.database:default}")
    private String database;

    @Value("${milvus.dimension:2048}")
    private int dimension;

    @Value("${milvus.metric-type:COSINE}")
    private String metricType;

    @Value("${milvus.model-version:default}")
    private String modelVersion;

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "milvus.enabled", havingValue = "true")
    public MilvusClientV2 milvusClient() {
        ConnectConfig.ConnectConfigBuilder builder = ConnectConfig.builder().uri(endpoint).dbName(database);
        if (token != null && !token.isBlank()) {
            builder.token(token);
        }
        return new MilvusClientV2(builder.build());
    }

    @Bean
    @ConditionalOnProperty(name = "milvus.enabled", havingValue = "true")
    public MilvusOperations milvusOperations(ObjectProvider<MilvusClientV2> clientProvider) {
        MilvusClientV2 client = clientProvider.getIfAvailable();
        return new SdkMilvusOperations(client, metricType);
    }

    @Bean
    @ConditionalOnProperty(name = "milvus.enabled", havingValue = "true")
    public MilvusVectorStore milvusVectorStore(MilvusOperations operations) {
        return new MilvusVectorStore(operations, dimension, metricType, modelVersion);
    }

    static final class SdkMilvusOperations implements MilvusOperations {
        private final MilvusClientV2 client;
        private final String configuredMetricType;
        private final Set<String> ensuredCollections = ConcurrentHashMap.newKeySet();

        SdkMilvusOperations(MilvusClientV2 client, String configuredMetricType) {
            this.client = client;
            this.configuredMetricType = configuredMetricType;
        }

        @Override
        public void ensureCollection(String collectionName, int dimension, String metricType) {
            requireClient();
            if (ensuredCollections.contains(collectionName)) {
                return;
            }
            synchronized (ensuredCollections) {
                if (ensuredCollections.contains(collectionName)) {
                    return;
                }
                Boolean exists = client.hasCollection(HasCollectionReq.builder()
                        .collectionName(collectionName)
                        .build());
                if (!Boolean.TRUE.equals(exists)) {
                    IndexParam.MetricType metric = metric(metricType);
                    IndexParam index = IndexParam.builder()
                            .fieldName("vector")
                            .indexName("vector_hnsw")
                            .indexType(IndexParam.IndexType.HNSW)
                            .metricType(metric)
                            .extraParams(Map.of("M", 16, "efConstruction", 200))
                            .build();
                    CreateCollectionReq.CollectionSchema schema = CreateCollectionReq.CollectionSchema.builder()
                            .enableDynamicField(false)
                            .fieldSchemaList(List.of(
                                    varcharField("id", 256, true),
                                    vectorField("vector", dimension),
                                    varcharField("fileMd5", 128, false),
                                    CreateCollectionReq.FieldSchema.builder().name("chunkId").dataType(DataType.Int32).build(),
                                    varcharField("textContent", 65535, false),
                                    CreateCollectionReq.FieldSchema.builder().name("pageNumber").dataType(DataType.Int32).build(),
                                    varcharField("anchorText", 8192, false),
                                    varcharField("modelVersion", 128, false),
                                    varcharField("userId", 255, false),
                                    varcharField("orgTag", 255, false),
                                    CreateCollectionReq.FieldSchema.builder().name("isPublic").dataType(DataType.Bool).build(),
                                    CreateCollectionReq.FieldSchema.builder().name("dimension").dataType(DataType.Int32).build()
                            ))
                            .build();
                    client.createCollection(CreateCollectionReq.builder()
                            .collectionName(collectionName)
                            .collectionSchema(schema)
                            .indexParams(List.of(index,
                                    scalarIndex("fileMd5"),
                                    scalarIndex("userId"),
                                    scalarIndex("orgTag"),
                                    scalarIndex("isPublic")))
                            .build());
                }
                client.loadCollection(LoadCollectionReq.builder()
                        .collectionName(collectionName)
                        .async(false)
                        .build());
                ensuredCollections.add(collectionName);
            }
        }

        @Override
        public void upsert(String collectionName, java.util.List<com.yizhaoqi.smartpai.vector.VectorRecord> records) {
            requireClient();
            if (records == null || records.isEmpty()) {
                return;
            }
            List<JsonObject> rows = records.stream().map(SdkMilvusOperations::toRow).toList();
            client.upsert(UpsertReq.builder()
                    .collectionName(collectionName)
                    .data(rows)
                    .build());
        }

        @Override
        public java.util.List<com.yizhaoqi.smartpai.vector.VectorSearchResult> search(String collectionName,
                                                                                         com.yizhaoqi.smartpai.vector.VectorSearchQuery query,
                                                                                         String filterExpression) {
            requireClient();
            if (query == null || query.queryVector().isEmpty()
                    || query.mode() == com.yizhaoqi.smartpai.vector.VectorSearchQuery.SearchMode.KEYWORD) {
                return List.of();
            }
            float[] vector = new float[query.queryVector().size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = query.queryVector().get(i);
            }
            SearchReq request = SearchReq.builder()
                    .collectionName(collectionName)
                    .annsField("vector")
                    .metricType(metric(configuredMetricType))
                    .topK(query.topK())
                    .filter(filterExpression == null || filterExpression.isBlank() ? null : filterExpression)
                    .outputFields(List.of("id", "fileMd5", "chunkId", "textContent", "pageNumber",
                            "anchorText", "modelVersion", "userId", "orgTag", "isPublic"))
                    .data(List.of(new FloatVec(vector)))
                    .build();
            SearchResp response = client.search(request);
            if (response == null || response.getSearchResults() == null || response.getSearchResults().isEmpty()) {
                return List.of();
            }
            List<com.yizhaoqi.smartpai.vector.VectorSearchResult> results = new ArrayList<>();
            for (SearchResp.SearchResult result : response.getSearchResults().get(0)) {
                Map<String, Object> entity = result.getEntity() == null ? Map.of() : result.getEntity();
                String id = stringValue(result.getId(), stringValue(entity.get("id"), ""));
                results.add(new com.yizhaoqi.smartpai.vector.VectorSearchResult(
                        id,
                        stringValue(entity.get("fileMd5"), ""),
                        intValue(entity.get("chunkId")),
                        stringValue(entity.get("textContent"), ""),
                        result.getScore() == null ? 0d : result.getScore(),
                        stringValue(entity.get("userId"), ""),
                        nullableString(entity.get("orgTag")),
                        booleanValue(entity.get("isPublic")),
                        nullableInt(entity.get("pageNumber")),
                        nullableString(entity.get("anchorText")),
                        query.mode().name()));
            }
            return results;
        }

        @Override
        public void deleteByFile(String collectionName, String fileMd5) {
            requireClient();
            delete(collectionName, "fileMd5 == '" + escape(fileMd5) + "'");
        }

        @Override
        public void deleteByFileAndUser(String collectionName, String fileMd5, String userId) {
            requireClient();
            delete(collectionName, "fileMd5 == '" + escape(fileMd5) + "' && userId == '" + escape(userId) + "'");
        }

        @Override
        public long countByFile(String collectionName, String fileMd5) {
            requireClient();
            QueryResp response = client.query(QueryReq.builder()
                    .collectionName(collectionName)
                    .filter("fileMd5 == '" + escape(fileMd5) + "'")
                    .outputFields(List.of("id"))
                    .limit(16384)
                    .build());
            return response == null || response.getQueryResults() == null ? 0L : response.getQueryResults().size();
        }

        @Override
        public boolean isHealthy() {
            if (client == null || !client.clientIsReady()) {
                return false;
            }
            try {
                return client.getServerVersion() != null;
            } catch (RuntimeException exception) {
                return false;
            }
        }

        private void delete(String collectionName, String filter) {
            client.delete(DeleteReq.builder().collectionName(collectionName).filter(filter).build());
        }

        private static JsonObject toRow(com.yizhaoqi.smartpai.vector.VectorRecord record) {
            JsonObject row = new JsonObject();
            row.addProperty("id", record.id());
            row.add("vector", new com.google.gson.Gson().toJsonTree(record.vector()));
            row.addProperty("fileMd5", record.fileMd5());
            row.addProperty("chunkId", record.chunkId());
            row.addProperty("textContent", record.textContent());
            row.addProperty("pageNumber", record.pageNumber() == null ? -1 : record.pageNumber());
            row.addProperty("anchorText", record.anchorText() == null ? "" : record.anchorText());
            row.addProperty("modelVersion", record.modelVersion());
            row.addProperty("userId", record.userId());
            row.addProperty("orgTag", record.orgTag() == null ? "" : record.orgTag());
            row.addProperty("isPublic", record.isPublic());
            row.addProperty("dimension", record.dimension());
            return row;
        }

        private static IndexParam.MetricType metric(String value) {
            try {
                return IndexParam.MetricType.valueOf((value == null ? "COSINE" : value).trim().toUpperCase());
            } catch (IllegalArgumentException exception) {
                return IndexParam.MetricType.COSINE;
            }
        }

        private static String escape(String value) {
            return value == null ? "" : value.replace("'", "\\'");
        }

        private static String stringValue(Object value, String fallback) {
            return value == null ? fallback : String.valueOf(value);
        }

        private static String nullableString(Object value) {
            if (value == null) return null;
            String text = String.valueOf(value);
            return text.isBlank() ? null : text;
        }

        private static int intValue(Object value) {
            return value instanceof Number number ? number.intValue() : value == null ? 0 : Integer.parseInt(String.valueOf(value));
        }

        private static Integer nullableInt(Object value) {
            if (value == null) return null;
            int number = intValue(value);
            return number < 0 ? null : number;
        }

        private static boolean booleanValue(Object value) {
            return value instanceof Boolean bool ? bool : value != null && Boolean.parseBoolean(String.valueOf(value));
        }

        private void requireClient() {
            if (client == null) {
                throw new IllegalStateException("Milvus is disabled");
            }
        }

        private static CreateCollectionReq.FieldSchema varcharField(String name, int maxLength, boolean primary) {
            return CreateCollectionReq.FieldSchema.builder()
                    .name(name)
                    .dataType(DataType.VarChar)
                    .maxLength(maxLength)
                    .isPrimaryKey(primary)
                    .autoID(false)
                    .build();
        }

        private static CreateCollectionReq.FieldSchema vectorField(String name, int dimension) {
            return CreateCollectionReq.FieldSchema.builder()
                    .name(name)
                    .dataType(DataType.FloatVector)
                    .dimension(dimension)
                    .build();
        }

        private static IndexParam scalarIndex(String fieldName) {
            return IndexParam.builder()
                    .fieldName(fieldName)
                    .indexName(fieldName + "_inverted")
                    .indexType(IndexParam.IndexType.INVERTED)
                    .build();
        }
    }
}
