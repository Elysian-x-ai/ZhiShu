package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.entity.EsDocument;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import com.yizhaoqi.smartpai.vector.VectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreCapabilities;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import com.yizhaoqi.smartpai.vector.VectorStoreStats;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Compatibility facade for callers that still use the historical ES service name.
 * All Elasticsearch SDK access lives in {@link ElasticsearchVectorStore}.
 */
@Service
public class ElasticsearchService implements VectorStore {
    private final ElasticsearchVectorStore delegate;

    public ElasticsearchService(ElasticsearchVectorStore delegate) {
        this.delegate = delegate;
    }

    public void bulkIndex(List<EsDocument> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        delegate.upsertBatch(documents.stream().map(document -> new VectorRecord(
                document.getId(), document.getFileMd5(), document.getChunkId(), document.getTextContent(),
                document.getPageNumber(), document.getAnchorText(), document.getVector(), document.getModelVersion(),
                document.getVector().length, document.getUserId(), document.getOrgTag(), document.isPublic()
        )).toList());
    }

    public void deleteByFileMd5(String fileMd5) {
        delegate.deleteByFile(fileMd5);
    }

    public void deleteByFileMd5AndUserId(String fileMd5, String userId) {
        delegate.deleteByFileAndUser(fileMd5, userId);
    }

    public long countByFileMd5(String fileMd5) {
        return delegate.countByFile(fileMd5);
    }

    @Override
    public void upsertBatch(List<VectorRecord> records) {
        delegate.upsertBatch(records);
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchQuery query) {
        return delegate.search(query);
    }

    @Override
    public void deleteByFile(String fileMd5) {
        delegate.deleteByFile(fileMd5);
    }

    @Override
    public void deleteByFileAndUser(String fileMd5, String userId) {
        delegate.deleteByFileAndUser(fileMd5, userId);
    }

    @Override
    public long countByFile(String fileMd5) {
        return delegate.countByFile(fileMd5);
    }

    @Override
    public VectorStoreHealth health() {
        return delegate.health();
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return delegate.capabilities();
    }

    @Override
    public VectorStoreStats stats() {
        return delegate.stats();
    }
}
