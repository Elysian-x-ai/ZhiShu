package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.mockito.ArgumentCaptor;

class VectorStoreMigrationServiceTest {
    @Test
    void migratesEsRecordsInBatchesAndMarksMigrationSucceeded() {
        VectorStoreMigrationRepository repository = mock(VectorStoreMigrationRepository.class);
        ElasticsearchVectorStore source = mock(ElasticsearchVectorStore.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStoreConfigService.SettingsView defaults = VectorStoreConfigService.SettingsView.defaults();
        VectorStoreConfigService.ProviderView milvus = defaults.providers().get("milvus");
        milvus = new VectorStoreConfigService.ProviderView(milvus.provider(), milvus.displayName(), milvus.endpoint(),
                milvus.databaseName(), milvus.collectionName(), milvus.dimension(), milvus.metricType(), true,
                false, milvus.credentialMasked());
        when(config.getSettings()).thenReturn(new VectorStoreConfigService.SettingsView(
                Map.of("es", defaults.providers().get("es"), "milvus", milvus),
                new VectorStoreConfigService.RuntimeState("es", "es", false, null, "IDLE")));
        when(source.exportAll()).thenReturn(List.of(record(1), record(2)));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreMigration.class));
        VectorStoreMigrationService service = new VectorStoreMigrationService(repository, source, router, config);

        VectorStoreMigration migration = service.start("milvus", "admin");

        assertEquals(VectorStoreMigration.Status.SUCCEEDED, migration.getStatus());
        assertEquals(2, migration.getSuccessCount());
        ArgumentCaptor<List<VectorRecord>> batches = ArgumentCaptor.forClass(List.class);
        verify(router).upsertOnProvider(org.mockito.Mockito.eq("milvus"), batches.capture());
        assertEquals(List.of("f:1:m", "f:2:m"), batches.getValue().stream().map(VectorRecord::id).toList());
        verify(config).markMigrationSucceeded("admin");
    }

    private static VectorRecord record(int chunk) {
        return new VectorRecord("f:" + chunk + ":m", "f", chunk, "text", null, null,
                new float[]{0.1f, 0.2f}, "m", 2, "u", null, true);
    }
}
