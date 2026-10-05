package com.yizhaoqi.smartpai.config;

import com.yizhaoqi.smartpai.vector.MilvusOperations;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.orm.iterator.QueryIterator;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.DescribeCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.collection.response.DescribeCollectionResp;
import io.milvus.v2.service.index.request.DescribeIndexReq;
import io.milvus.v2.service.index.response.DescribeIndexResp;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.request.QueryIteratorReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.UpsertReq;
import io.milvus.v2.service.vector.request.data.FloatVec;
import io.milvus.v2.service.vector.response.SearchResp;
import com.google.gson.JsonObject;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Locale;

@Configuration
public class MilvusConfig {
    static final class SdkMilvusOperations implements MilvusOperations {
        private final MilvusClientV2 client;
        private final String configuredMetricType;
        private final Map<String, CollectionSignature> ensuredCollections = new ConcurrentHashMap<>();

        SdkMilvusOperations(MilvusClientV2 client, String configuredMetricType) {
            this.client = client;
            this.configuredMetricType = configuredMetricType;
        }

        @Override
        public void ensureCollection(String collectionName, int dimension, String metricType) {
            requireClient();
            IndexParam.MetricType expectedMetric = metric(metricType);
            if (dimension <= 0) {
                throw new IllegalArgumentException("Milvus collection dimension must be greater than zero");
            }
            CollectionSignature expectedSignature = new CollectionSignature(dimension, expectedMetric);
            if (expectedSignature.equals(ensuredCollections.get(collectionName))) {
                return;
            }
            synchronized (ensuredCollections) {
                if (expectedSignature.equals(ensuredCollections.get(collectionName))) {
                    return;
                }
                Boolean exists = client.hasCollection(HasCollectionReq.builder()
                        .collectionName(collectionName)
                        .build());
                if (!Boolean.TRUE.equals(exists)) {
                    IndexParam index = IndexParam.builder()
                            .fieldName("vector")
                            .indexName("vector_hnsw")
                            .indexType(IndexParam.IndexType.HNSW)
                            .metricType(expectedMetric)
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
                } else {
                    validateExistingCollection(collectionName, dimension, expectedMetric);
                }
                client.loadCollection(LoadCollectionReq.builder()
                        .collectionName(collectionName)
                        .async(false)
                        .build());
                ensuredCollections.put(collectionName, expectedSignature);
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
            QueryIterator iterator = client.queryIterator(QueryIteratorReq.builder()
                    .collectionName(collectionName)
                    .expr("fileMd5 == '" + escape(fileMd5) + "'")
                    .outputFields(List.of("id"))
                    .batchSize(1_000)
                    .build());
            if (iterator == null) {
                return 0L;
            }
            long count = 0L;
            try {
                while (true) {
                    List<io.milvus.response.QueryResultsWrapper.RowRecord> rows = iterator.next();
                    if (rows == null || rows.isEmpty()) {
                        return count;
                    }
                    count += rows.size();
                }
            } finally {
                iterator.close();
            }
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
                IndexParam.MetricType parsed = IndexParam.MetricType.valueOf(
                        (value == null || value.isBlank() ? "COSINE" : value).trim().toUpperCase(Locale.ROOT));
                if (parsed == IndexParam.MetricType.INVALID
                        || parsed == IndexParam.MetricType.HAMMING
                        || parsed == IndexParam.MetricType.JACCARD) {
                    throw new IllegalArgumentException("Unsupported Milvus metric type: " + value);
                }
                return parsed;
            } catch (IllegalArgumentException exception) {
                if (exception.getMessage() != null && exception.getMessage().startsWith("Unsupported Milvus metric type")) {
                    throw exception;
                }
                throw new IllegalArgumentException("Unsupported Milvus metric type: " + value, exception);
            }
        }

        private record CollectionSignature(int dimension, IndexParam.MetricType metricType) {
        }

        private void validateExistingCollection(String collectionName, int expectedDimension,
                                                IndexParam.MetricType expectedMetric) {
            DescribeCollectionResp description = client.describeCollection(DescribeCollectionReq.builder()
                    .collectionName(collectionName)
                    .build());
            if (description == null || description.getCollectionSchema() == null) {
                throw new IllegalStateException("Milvus collection " + collectionName + " has no readable schema");
            }
            CreateCollectionReq.FieldSchema vectorField = description.getCollectionSchema().getField("vector");
            if (vectorField == null || vectorField.getDataType() != DataType.FloatVector
                    || vectorField.getDimension() == null || vectorField.getDimension() != expectedDimension) {
                Integer actualDimension = vectorField == null ? null : vectorField.getDimension();
                throw new IllegalStateException("Milvus collection " + collectionName
                        + " vector dimension mismatch: expected " + expectedDimension + ", actual " + actualDimension);
            }

            DescribeIndexResp indexDescription = client.describeIndex(DescribeIndexReq.builder()
                    .collectionName(collectionName)
                    .fieldName("vector")
                    .build());
            DescribeIndexResp.IndexDesc vectorIndex = indexDescription == null
                    ? null : indexDescription.getIndexDescByFieldName("vector");
            if (vectorIndex == null || vectorIndex.getMetricType() == null
                    || vectorIndex.getMetricType() == IndexParam.MetricType.INVALID) {
                throw new IllegalStateException("Milvus collection " + collectionName
                        + " has no valid vector index metric");
            }
            if (vectorIndex.getMetricType() != expectedMetric) {
                throw new IllegalStateException("Milvus collection " + collectionName
                        + " metric mismatch: expected " + expectedMetric
                        + ", actual " + vectorIndex.getMetricType());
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
