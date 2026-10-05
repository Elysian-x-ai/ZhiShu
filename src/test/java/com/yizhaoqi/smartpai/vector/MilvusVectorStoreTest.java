package com.yizhaoqi.smartpai.vector;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MilvusVectorStoreTest {
    @Test
    void namesCollectionByModelAndDimension() {
        assertEquals("knowledge_base__text_embedding_v4__2048",
                MilvusVectorStore.collectionName("text_embedding_v4", 2048));
    }

    @Test
    void rejectsRecordsWithUnexpectedDimension() {
        MilvusOperations operations = mock(MilvusOperations.class);
        MilvusVectorStore store = new MilvusVectorStore(operations, 2048, "COSINE");
        VectorRecord record = new VectorRecord("f:1:m", "f", 1, "text", null, null,
                new float[]{1f, 2f}, "m", 2, "u", null, false);

        assertThrows(IllegalArgumentException.class, () -> store.upsertBatch(List.of(record)));
    }

    @Test
    void passesAclFilterAndCitationFieldsThroughSearch() {
        MilvusOperations operations = mock(MilvusOperations.class);
        when(operations.search(any(), any(), any())).thenReturn(List.of(new VectorSearchResult(
                "f:1:m", "f", 1, "text", 0.9, "u", "team", true, 3, "heading", "SEMANTIC")));
        MilvusVectorStore store = new MilvusVectorStore(operations, 2, "COSINE", "legacy-model");

        List<VectorSearchResult> results = store.search(new VectorSearchQuery(
                List.of(1f, 2f), "", 5, "u", List.of("team"), true,
                VectorSearchQuery.SearchMode.SEMANTIC));

        assertEquals(3, results.get(0).pageNumber());
        assertEquals("heading", results.get(0).anchorText());
        verify(operations).search(eq("knowledge_base__legacy_model__2"), any(), eq("(userId == 'u' || orgTag == 'team' || isPublic == true)"));
    }

    @Test
    void usesConfiguredModelVersionAfterRestart() {
        MilvusOperations operations = mock(MilvusOperations.class);
        MilvusVectorStore restartedStore = new MilvusVectorStore(
                operations, 2, "COSINE", "aliyun:text-embedding-v4:2");

        restartedStore.search(new VectorSearchQuery(
                List.of(1f, 2f), "", 5, "u", List.of(), true,
                VectorSearchQuery.SearchMode.SEMANTIC));

        verify(operations).search(
                eq("knowledge_base__aliyun_text_embedding_v4_2__2"), any(),
                eq("(userId == 'u' || isPublic == true)"));
    }

    @Test
    void refusesUnconfiguredModelVersionInsteadOfReadingDefaultCollection() {
        MilvusOperations operations = mock(MilvusOperations.class);
        MilvusVectorStore store = new MilvusVectorStore(operations, 2, "COSINE", "default");

        assertThrows(IllegalStateException.class, () -> store.search(new VectorSearchQuery(
                List.of(1f, 2f), "", 5, "u", List.of(), true,
                VectorSearchQuery.SearchMode.SEMANTIC)));
        verifyNoInteractions(operations);
    }

    @Test
    void generatesMatchNoneFilterWhenNoAclIsProvided() {
        MilvusOperations operations = mock(MilvusOperations.class);
        MilvusVectorStore store = new MilvusVectorStore(
                operations, 2, "COSINE", "aliyun:text-embedding-v4:2");

        store.search(new VectorSearchQuery(
                List.of(1f, 2f), "", 5, "", List.of(), false,
                VectorSearchQuery.SearchMode.SEMANTIC));

        verify(operations).search(
                eq("knowledge_base__aliyun_text_embedding_v4_2__2"), any(),
                eq("(isPublic == true && isPublic == false)"));
    }

    @Test
    void unavailableOperationsProduceUnavailableHealth() {
        MilvusOperations operations = mock(MilvusOperations.class);
        when(operations.isHealthy()).thenReturn(false);
        MilvusVectorStore store = new MilvusVectorStore(operations, 2, "COSINE");

        assertTrue(store.health().status() == VectorStoreHealth.Status.UNAVAILABLE);
    }
}
