package com.yizhaoqi.smartpai.vector;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.ClosePointInTimeRequest;
import co.elastic.clients.elasticsearch.core.CountResponse;
import co.elastic.clients.elasticsearch.core.DeleteByQueryRequest;
import co.elastic.clients.elasticsearch.core.OpenPointInTimeResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.indices.IndicesStatsResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.util.ObjectBuilder;
import com.yizhaoqi.smartpai.entity.EsDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Objects;
import java.util.List;

@Service("elasticsearchVectorStore")
public class ElasticsearchVectorStore implements VectorStore {
    private static final Logger logger = LoggerFactory.getLogger(ElasticsearchVectorStore.class);
    public static final String INDEX_NAME = "knowledge_base";

    private final ElasticsearchClient client;

    public ElasticsearchVectorStore(ElasticsearchClient client) {
        this.client = client;
    }

    @Override
    public void upsertBatch(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        try {
            List<BulkOperation> operations = records.stream()
                    .map(record -> BulkOperation.of(op -> op.index(index -> index
                            .index(INDEX_NAME)
                            .id(record.id())
                            .document(toEsDocument(record)))))
                    .toList();
            var response = client.bulk(BulkRequest.of(request -> request.operations(operations)));
            if (response.errors()) {
                String reason = response.items().stream()
                        .map(BulkResponseItem::error)
                        .filter(error -> error != null)
                        .map(error -> error.reason())
                        .findFirst()
                        .orElse("unknown bulk error");
                throw new IllegalStateException("Elasticsearch bulk upsert failed: " + reason);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("Elasticsearch bulk upsert failed", exception);
        }
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchQuery query) {
        try {
            SearchResponse<EsDocument> response = client.search(builder -> {
                builder.index(INDEX_NAME);
                if (query.mode() != VectorSearchQuery.SearchMode.KEYWORD && !query.queryVector().isEmpty()) {
                    int recallK = Math.max(query.topK() * 30, query.topK());
                    builder.knn(knn -> knn
                            .field("vector")
                            .queryVector(query.queryVector())
                            .k(recallK)
                            .numCandidates(recallK));
                }

                Query filter = permissionFilter(query);
                if (query.mode() == VectorSearchQuery.SearchMode.SEMANTIC || query.keyword().isBlank()) {
                    builder.query(filter);
                } else {
                    builder.query(q -> q.bool(bool -> bool
                            .must(must -> must.match(match -> match.field("textContent").query(query.keyword())))
                            .filter(filter)));
                }

                if (query.mode() == VectorSearchQuery.SearchMode.HYBRID && !query.keyword().isBlank()) {
                    int recallK = Math.max(query.topK() * 30, query.topK());
                    builder.rescore(rescore -> rescore
                            .windowSize(recallK)
                            .query(rescoreQuery -> rescoreQuery
                                    .queryWeight(0.2d)
                                    .rescoreQueryWeight(1.0d)
                                    .query(inner -> inner.match(match -> match
                                            .field("textContent")
                                            .query(query.keyword())
                                            .operator(Operator.And)))));
                }
                builder.size(query.topK());
                return builder;
            }, EsDocument.class);

            return response.hits().hits().stream()
                    .filter(hit -> hit.source() != null)
                    .map(hit -> {
                        EsDocument source = hit.source();
                        return new VectorSearchResult(
                                stableIdFor(source), source.getFileMd5(), source.getChunkId(), source.getTextContent(),
                                hit.score() == null ? 0d : hit.score(), source.getUserId(), source.getOrgTag(),
                                source.isPublic(), source.getPageNumber(), source.getAnchorText(),
                                query.mode().name());
                    })
                    .toList();
        } catch (Exception exception) {
            // Keep provider diagnostics aggregate-only; request text, query vectors and
            // transport payloads must never be emitted into application logs.
            logger.warn("Elasticsearch vector search failed: {}", exception.getClass().getSimpleName());
            throw new IllegalStateException("Elasticsearch vector search failed", exception);
        }
    }

    @Override
    public void deleteByFile(String fileMd5) {
        deleteByQuery(q -> q.term(term -> term.field("fileMd5").value(fileMd5)));
    }

    @Override
    public void deleteByFileAndUser(String fileMd5, String userId) {
        deleteByQuery(q -> q.bool(bool -> bool
                .filter(filter -> filter.term(term -> term.field("fileMd5").value(fileMd5)))
                .filter(filter -> filter.term(term -> term.field("userId").value(userId)))));
    }

    @Override
    public long countByFile(String fileMd5) {
        try {
            CountResponse response = client.count(co.elastic.clients.elasticsearch.core.CountRequest.of(request -> request
                    .index(INDEX_NAME)
                    .query(q -> q.term(term -> term.field("fileMd5").value(fileMd5)))));
            return response.count();
        } catch (Exception exception) {
            throw new IllegalStateException("Elasticsearch count failed", exception);
        }
    }

    @Override
    public VectorStoreHealth health() {
        try {
            client.info();
            return VectorStoreHealth.healthy("Elasticsearch is reachable");
        } catch (Exception exception) {
            return VectorStoreHealth.unavailable("Elasticsearch is unavailable: " + exception.getMessage());
        }
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return new VectorStoreCapabilities(true, true, true, true);
    }

    @Override
    public VectorStoreStats stats() {
        try {
            IndicesStatsResponse response = client.indices().stats(request -> request.index(INDEX_NAME));
            var indexStats = response.indices().get(INDEX_NAME);
            var total = indexStats == null ? null : indexStats.total();
            var docs = total == null ? null : total.docs();
            var store = total == null ? null : total.store();
            return new VectorStoreStats(
                    docs == null ? 0L : docs.count(),
                    docs == null ? null : docs.deleted(),
                    store == null ? null : store.sizeInBytes());
        } catch (Exception exception) {
            throw new IllegalStateException("Elasticsearch statistics failed", exception);
        }
    }

    /** Streams the current ES payload for an administrative migration. */
    public List<VectorRecord> exportAll() {
        String pitId = null;
        try {
            OpenPointInTimeResponse opened = client.openPointInTime(request -> request
                    .index(INDEX_NAME)
                    .keepAlive(keepAlive -> keepAlive.time("5m")));
            pitId = opened.id();
            if (pitId == null || pitId.isBlank()) {
                throw new IllegalStateException("Elasticsearch vector export PIT is missing an id");
            }
            List<VectorRecord> records = new ArrayList<>();
            List<FieldValue> searchAfter = null;
            final int pageSize = 1_000;
            while (true) {
                List<FieldValue> cursor = searchAfter;
                String currentPitId = pitId;
                SearchRequest request = SearchRequest.of(builder -> {
                    builder.pit(pit -> pit.id(currentPitId).keepAlive(keepAlive -> keepAlive.time("5m")))
                            .query(query -> query.matchAll(matchAll -> matchAll))
                            // _shard_doc is Elasticsearch's unique, efficient PIT cursor.
                            .sort(sort -> sort.field(field -> field.field("_shard_doc").order(SortOrder.Asc)))
                            .size(pageSize);
                    if (cursor != null && !cursor.isEmpty()) {
                        builder.searchAfter(cursor);
                    }
                    return builder;
                });
                SearchResponse<EsDocument> response = client.search(request, EsDocument.class);
                List<co.elastic.clients.elasticsearch.core.search.Hit<EsDocument>> hits = response.hits().hits();
                if (hits.isEmpty()) {
                    break;
                }
                hits.stream()
                        .filter(hit -> hit.source() != null && hit.source().getVector() != null)
                        .map(ElasticsearchVectorStore::toVectorRecord)
                        .forEach(records::add);
                List<FieldValue> next = hits.get(hits.size() - 1).sort();
                if (hits.size() < pageSize) {
                    break;
                }
                if (next == null || next.isEmpty()) {
                    throw new IllegalStateException("Elasticsearch vector export page is missing a search-after cursor");
                }
                if (Objects.equals(next, searchAfter)) {
                    throw new IllegalStateException("Elasticsearch vector export search-after cursor did not advance");
                }
                searchAfter = next;
            }
            return records;
        } catch (Exception exception) {
            throw new IllegalStateException("Elasticsearch vector export failed", exception);
        } finally {
            if (pitId != null && !pitId.isBlank()) {
                try {
                    String finalPitId = pitId;
                    client.closePointInTime(ClosePointInTimeRequest.of(request -> request.id(finalPitId)));
                } catch (Exception closeFailure) {
                    logger.warn("Elasticsearch vector export PIT close failed", closeFailure);
                }
            }
        }
    }

    private static VectorRecord toVectorRecord(co.elastic.clients.elasticsearch.core.search.Hit<EsDocument> hit) {
        EsDocument source = hit.source();
        String modelVersion = source.getModelVersion() == null || source.getModelVersion().isBlank()
                ? "default" : source.getModelVersion().trim();
        return new VectorRecord(stableIdFor(source), source.getFileMd5(), source.getChunkId(), source.getTextContent(),
                source.getPageNumber(), source.getAnchorText(), source.getVector(), modelVersion,
                source.getVector().length, source.getUserId(), source.getOrgTag(), source.isPublic());
    }

    private static String stableIdFor(EsDocument source) {
        if (source == null || source.getFileMd5() == null || source.getFileMd5().isBlank()) {
            throw new IllegalStateException("Elasticsearch vector is missing fileMd5");
        }
        String modelVersion = source.getModelVersion() == null || source.getModelVersion().isBlank()
                ? "default" : source.getModelVersion().trim();
        if (source.getChunkId() == null || source.getChunkId() < 0) {
            throw new IllegalStateException("Elasticsearch vector is missing chunkId");
        }
        return VectorStoreId.stableId(source.getFileMd5(), source.getChunkId(), modelVersion);
    }

    static VectorSearchResult toSearchResult(VectorRecord record, double score, String retrievalMode) {
        return new VectorSearchResult(
                record.id(), record.fileMd5(), record.chunkId(), record.textContent(), score,
                record.userId(), record.orgTag(), record.isPublic(), record.pageNumber(), record.anchorText(),
                retrievalMode);
    }

    private EsDocument toEsDocument(VectorRecord record) {
        return new EsDocument(
                record.id(), record.fileMd5(), record.chunkId(), record.textContent(), record.pageNumber(),
                record.anchorText(), record.vector(), record.modelVersion(), record.userId(), record.orgTag(),
                record.isPublic());
    }

    private Query permissionFilter(VectorSearchQuery query) {
        List<Query> allowed = new ArrayList<>();
        if (query.userId() != null && !query.userId().isBlank()) {
            allowed.add(Query.of(item -> item.term(term -> term.field("userId").value(query.userId()))));
        }
        if (query.includePublic()) {
            allowed.add(Query.of(item -> item.term(term -> term.field("isPublic").value(true))));
        }
        for (String tag : query.orgTags()) {
            allowed.add(Query.of(item -> item.term(term -> term.field("orgTag").value(tag))));
        }
        if (allowed.isEmpty()) {
            return Query.of(item -> item.matchNone(matchNone -> matchNone));
        }
        return Query.of(item -> item.bool(bool -> {
            allowed.forEach(allowedQuery -> bool.should(allowedQuery));
            bool.minimumShouldMatch("1");
            return bool;
        }));
    }

    private void deleteByQuery(java.util.function.Function<Query.Builder, ObjectBuilder<Query>> queryBuilder) {
        try {
            client.deleteByQuery(DeleteByQueryRequest.of(request -> request
                    .index(INDEX_NAME)
                    .query(queryBuilder.apply(new Query.Builder()).build())));
        } catch (Exception exception) {
            throw new IllegalStateException("Elasticsearch delete failed", exception);
        }
    }
}
