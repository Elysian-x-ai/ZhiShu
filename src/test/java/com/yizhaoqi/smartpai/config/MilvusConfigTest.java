package com.yizhaoqi.smartpai.config;

import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.response.DescribeCollectionResp;
import io.milvus.v2.service.index.response.DescribeIndexResp;
import io.milvus.orm.iterator.QueryIterator;
import io.milvus.response.QueryResultsWrapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MilvusConfigTest {
    @Test
    void validatesExistingCollectionDimensionAndMetricBeforeLoading() {
        MilvusClientV2 client = mock(MilvusClientV2.class);
        when(client.hasCollection(any())).thenReturn(true);
        when(client.describeCollection(any())).thenReturn(collectionWithDimension(3));
        when(client.describeIndex(any())).thenReturn(indexWithMetric(IndexParam.MetricType.COSINE));

        MilvusConfig.SdkMilvusOperations operations = new MilvusConfig.SdkMilvusOperations(client, "COSINE");

        assertDoesNotThrow(() -> operations.ensureCollection("knowledge_base__model__3", 3, "COSINE"));
        verify(client).describeCollection(any());
        verify(client).describeIndex(any());
        verify(client).loadCollection(any());
    }

    @Test
    void rejectsExistingCollectionWithUnexpectedDimension() {
        MilvusClientV2 client = mock(MilvusClientV2.class);
        when(client.hasCollection(any())).thenReturn(true);
        when(client.describeCollection(any())).thenReturn(collectionWithDimension(2));

        MilvusConfig.SdkMilvusOperations operations = new MilvusConfig.SdkMilvusOperations(client, "COSINE");

        assertThrows(IllegalStateException.class,
                () -> operations.ensureCollection("knowledge_base__model__3", 3, "COSINE"));
        verify(client, never()).loadCollection(any());
    }

    @Test
    void rejectsExistingCollectionWithUnexpectedMetric() {
        MilvusClientV2 client = mock(MilvusClientV2.class);
        when(client.hasCollection(any())).thenReturn(true);
        when(client.describeCollection(any())).thenReturn(collectionWithDimension(3));
        when(client.describeIndex(any())).thenReturn(indexWithMetric(IndexParam.MetricType.IP));

        MilvusConfig.SdkMilvusOperations operations = new MilvusConfig.SdkMilvusOperations(client, "COSINE");

        assertThrows(IllegalStateException.class,
                () -> operations.ensureCollection("knowledge_base__model__3", 3, "COSINE"));
        verify(client, never()).loadCollection(any());
    }

    @Test
    void rejectsUnknownMetricInsteadOfFallingBackToCosine() {
        MilvusClientV2 client = mock(MilvusClientV2.class);
        MilvusConfig.SdkMilvusOperations operations = new MilvusConfig.SdkMilvusOperations(client, "COSINE");

        assertThrows(IllegalArgumentException.class,
                () -> operations.ensureCollection("knowledge_base__model__3", 3, "NOT_A_METRIC"));
        verify(client, never()).hasCollection(any());
    }

    @Test
    void countsAllMatchingRowsThroughMilvusIterator() {
        MilvusClientV2 client = mock(MilvusClientV2.class);
        QueryIterator iterator = mock(QueryIterator.class);
        when(client.queryIterator(any())).thenReturn(iterator);
        QueryResultsWrapper.RowRecord row = new QueryResultsWrapper.RowRecord();
        when(iterator.next()).thenReturn(
                List.of(row, row), List.of(row), List.of());

        MilvusConfig.SdkMilvusOperations operations = new MilvusConfig.SdkMilvusOperations(client, "COSINE");

        assertEquals(3L, operations.countByFile("knowledge_base__model__3", "file"));
        verify(iterator).close();
    }

    private static DescribeCollectionResp collectionWithDimension(int dimension) {
        CreateCollectionReq.FieldSchema vector = CreateCollectionReq.FieldSchema.builder()
                .name("vector")
                .dataType(DataType.FloatVector)
                .dimension(dimension)
                .build();
        return DescribeCollectionResp.builder()
                .collectionSchema(CreateCollectionReq.CollectionSchema.builder()
                        .fieldSchemaList(List.of(vector))
                        .build())
                .build();
    }

    private static DescribeIndexResp indexWithMetric(IndexParam.MetricType metric) {
        return DescribeIndexResp.builder()
                .indexDescriptions(List.of(DescribeIndexResp.IndexDesc.builder()
                        .fieldName("vector")
                        .metricType(metric)
                        .build()))
                .build();
    }
}
