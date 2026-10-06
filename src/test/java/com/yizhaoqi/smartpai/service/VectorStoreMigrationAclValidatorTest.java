package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VectorStoreMigrationAclValidatorTest {
    @Test
    void acceptsOwnerAndPublicCitationMatches() {
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorRecord record = record(true);
        VectorSearchResult hit = result(record);
        when(router.searchOnProviderStrict(any(), any())).thenReturn(List.of(hit));

        assertDoesNotThrow(() -> new VectorStoreMigrationAclValidator(router, 10)
                .validate("milvus", List.of(record)));
    }

    @Test
    void rejectsPrivateRecordVisibleToAnonymousSearch() {
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorRecord record = record(false);
        VectorSearchResult hit = result(record);
        when(router.searchOnProviderStrict(any(), any())).thenReturn(List.of(hit));

        assertThrows(IllegalStateException.class, () -> new VectorStoreMigrationAclValidator(router, 10)
                .validate("milvus", List.of(record)));
    }

    @Test
    void rejectsCitationTextMismatch() {
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorRecord record = record(true);
        VectorSearchResult hit = new VectorSearchResult(record.id(), record.fileMd5(), record.chunkId(),
                "tampered text", 1d, record.userId(), record.orgTag(), record.isPublic(),
                record.pageNumber(), record.anchorText(), "SEMANTIC");
        when(router.searchOnProviderStrict(any(), any())).thenReturn(List.of(hit));

        assertThrows(IllegalStateException.class, () -> new VectorStoreMigrationAclValidator(router, 10)
                .validate("milvus", List.of(record)));
    }

    @Test
    void rejectsCitationAclMismatch() {
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorRecord record = record(true);
        VectorSearchResult hit = new VectorSearchResult(record.id(), record.fileMd5(), record.chunkId(),
                record.textContent(), 1d, "another-user", record.orgTag(), record.isPublic(),
                record.pageNumber(), record.anchorText(), "SEMANTIC");
        when(router.searchOnProviderStrict(any(), any())).thenReturn(List.of(hit));

        assertThrows(IllegalStateException.class, () -> new VectorStoreMigrationAclValidator(router, 10)
                .validate("milvus", List.of(record)));
    }

    private static VectorRecord record(boolean isPublic) {
        return new VectorRecord("f:1:m", "f", 1, "text", 2, "anchor",
                new float[]{0.1f, 0.2f}, "m", 2, "u", "org", isPublic);
    }

    private static VectorSearchResult result(VectorRecord record) {
        return new VectorSearchResult(record.id(), record.fileMd5(), record.chunkId(), record.textContent(),
                1d, record.userId(), record.orgTag(), record.isPublic(), record.pageNumber(), record.anchorText(),
                "SEMANTIC");
    }
}
