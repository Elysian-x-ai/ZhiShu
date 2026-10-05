package com.yizhaoqi.smartpai.vector;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.CountResponse;
import co.elastic.clients.elasticsearch.core.OpenPointInTimeResponse;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch._types.ShardStatistics;
import com.yizhaoqi.smartpai.entity.EsDocument;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

class ElasticsearchVectorStoreTest {
    @Test
    void exposesExistingElasticsearchCapabilities() {
        ElasticsearchVectorStore store = new ElasticsearchVectorStore(mock(ElasticsearchClient.class));

        assertTrue(store.capabilities().semanticSearch());
        assertTrue(store.capabilities().keywordSearch());
        assertTrue(store.capabilities().hybridSearch());
        assertTrue(store.capabilities().scalarFiltering());
    }

    @Test
    void convertsSearchFieldsWithoutDroppingCitationMetadata() {
        VectorRecord record = new VectorRecord(
                "file:2:model", "file", 2, "content", 7, "heading",
                new float[]{0.1f, 0.2f}, "model", 2, "user", "org", true
        );

        VectorSearchResult result = ElasticsearchVectorStore.toSearchResult(record, 0.88d, "HYBRID");

        assertEquals("file", result.fileMd5());
        assertEquals(2, result.chunkId());
        assertEquals(7, result.pageNumber());
        assertEquals("heading", result.anchorText());
        assertEquals("HYBRID", result.retrievalMode());
    }

    @Test
    void bulkUpsertUsesStableDocumentId() throws Exception {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        BulkResponse response = BulkResponse.of(builder -> builder.errors(false).took(0L).items(List.of()));
        when(client.bulk(any(co.elastic.clients.elasticsearch.core.BulkRequest.class))).thenReturn(response);
        ElasticsearchVectorStore store = new ElasticsearchVectorStore(client);

        store.upsertBatch(List.of(new VectorRecord(
                "file:2:model", "file", 2, "content", null, null,
                new float[]{0.1f, 0.2f}, "model", 2, "user", null, false
        )));
    }

    @Test
    void countMapsElasticsearchResponse() throws Exception {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        CountResponse response = CountResponse.of(builder -> builder
                .count(4L)
                .shards(ShardStatistics.of(shards -> shards.total(1).successful(1).failed(0))));
        when(client.count(any(co.elastic.clients.elasticsearch.core.CountRequest.class))).thenReturn(response);
        ElasticsearchVectorStore store = new ElasticsearchVectorStore(client);

        assertEquals(4L, store.countByFile("file"));
    }

    @Test
    void propagatesSearchFailureSoRouterCanFallback() throws Exception {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        doThrow(new RuntimeException("es unavailable")).when(client)
                .search(any(co.elastic.clients.elasticsearch.core.SearchRequest.class),
                        org.mockito.ArgumentMatchers.eq(EsDocument.class));
        ElasticsearchVectorStore store = new ElasticsearchVectorStore(client);

        VectorSearchQuery query = new VectorSearchQuery(List.of(0.1f, 0.2f), "keyword", 3,
                "user", List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC);
        assertThrows(IllegalStateException.class, () -> store.search(query));
    }

    @Test
    void exportAllUsesPitAndShardDocForStablePagination() throws Exception {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        when(client.openPointInTime(any(co.elastic.clients.elasticsearch.core.OpenPointInTimeRequest.class)))
                .thenReturn(OpenPointInTimeResponse.of(builder -> builder.id("pit-1")));
        AtomicReference<SearchRequest> captured = new AtomicReference<>();
        when(client.search(any(SearchRequest.class),
                org.mockito.ArgumentMatchers.eq(EsDocument.class))).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return SearchResponse.of(builder -> builder
                    .took(0L)
                    .timedOut(false)
                    .shards(shards -> shards.total(1).successful(1).skipped(0).failed(0))
                    .hits(hits -> hits.hits(List.of())));
        });
        ElasticsearchVectorStore store = new ElasticsearchVectorStore(client);

        assertEquals(List.of(), store.exportAll());

        assertEquals("pit-1", captured.get().pit().id());
        assertEquals("_shard_doc", captured.get().sort().get(0).field().field());
        org.mockito.Mockito.verify(client).closePointInTime(
                any(co.elastic.clients.elasticsearch.core.ClosePointInTimeRequest.class));
    }

    @Test
    void exportAllRebuildsStableIdInsteadOfKeepingLegacyRandomEsId() throws Exception {
        ElasticsearchClient client = mock(ElasticsearchClient.class);
        when(client.openPointInTime(any(co.elastic.clients.elasticsearch.core.OpenPointInTimeRequest.class)))
                .thenReturn(OpenPointInTimeResponse.of(builder -> builder.id("pit-1")));
        EsDocument document = new EsDocument("legacy-random-id", "file", 3, "text", 2,
                "anchor", new float[]{0.1f, 0.2f}, "model-v2", "user", "org", true);
        when(client.search(any(SearchRequest.class), org.mockito.ArgumentMatchers.eq(EsDocument.class)))
                .thenReturn(SearchResponse.of(builder -> builder
                        .took(0L).timedOut(false)
                        .shards(shards -> shards.total(1).successful(1).skipped(0).failed(0))
                        .hits(hits -> hits.hits(List.of(
                                co.elastic.clients.elasticsearch.core.search.Hit.of(hit -> hit
                                        .index("knowledge_base").id("legacy-random-id").source(document)))))));

        List<VectorRecord> exported = new ElasticsearchVectorStore(client).exportAll();

        assertEquals("file:3:model-v2", exported.get(0).id());
    }
}
