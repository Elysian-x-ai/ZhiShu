package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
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
                milvus.databaseName(), milvus.collectionName(), 2, milvus.metricType(), true,
                false, milvus.credentialMasked());
        when(config.getSettings()).thenReturn(new VectorStoreConfigService.SettingsView(
                Map.of("es", defaults.providers().get("es"), "milvus", milvus),
                new VectorStoreConfigService.RuntimeState("es", "es", false, null, "IDLE")));
        when(source.exportAll()).thenReturn(List.of(record(1), record(2)));
        when(router.healthByProvider()).thenReturn(Map.of("milvus", VectorStoreHealth.healthy("ok")));
        when(router.countOnProvider("milvus", "f")).thenReturn(2L);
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

    @Test
    void failedMigrationCanResumeFromPersistedCheckpoint() {
        VectorStoreMigrationRepository repository = mock(VectorStoreMigrationRepository.class);
        ElasticsearchVectorStore source = mock(ElasticsearchVectorStore.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreConfigService config = enabledMilvusConfig();
        when(source.exportAll()).thenReturn(List.of(record(1), record(2)));
        when(router.healthByProvider()).thenReturn(Map.of("milvus", VectorStoreHealth.healthy("ok")));
        when(router.countOnProvider("milvus", "f")).thenReturn(2L);
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreMigration.class));
        VectorStoreMigration failed = new VectorStoreMigration();
        failed.setId(9L);
        failed.setSourceProvider("es");
        failed.setTargetProvider("milvus");
        failed.setStatus(VectorStoreMigration.Status.FAILED);
        failed.setTotalCount(2);
        failed.setCheckpoint(1);
        failed.setSuccessCount(1);
        when(repository.findById(9L)).thenReturn(java.util.Optional.of(failed));
        VectorStoreMigrationService service = new VectorStoreMigrationService(repository, source, router, config);

        VectorStoreMigration resumed = service.retry(9L, "admin");

        assertEquals(VectorStoreMigration.Status.SUCCEEDED, resumed.getStatus());
        assertEquals(2, resumed.getCheckpoint());
        verify(router).upsertOnProvider(org.mockito.Mockito.eq("milvus"),
                org.mockito.ArgumentMatchers.argThat(batch -> batch.size() == 1 && batch.get(0).chunkId() == 2));
        verify(config).markMigrationSucceeded("admin");
    }

    @Test
    void migrationValidationFailurePreventsCutover() {
        VectorStoreMigrationRepository repository = mock(VectorStoreMigrationRepository.class);
        ElasticsearchVectorStore source = mock(ElasticsearchVectorStore.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreConfigService config = enabledMilvusConfig();
        when(source.exportAll()).thenReturn(List.of(record(1)));
        when(router.healthByProvider()).thenReturn(Map.of("milvus", VectorStoreHealth.unavailable("down")));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreMigration.class));
        VectorStoreMigrationService service = new VectorStoreMigrationService(repository, source, router, config);

        VectorStoreMigration failed = service.start("milvus", "admin");

        assertEquals(VectorStoreMigration.Status.FAILED, failed.getStatus());
        verify(config, org.mockito.Mockito.never()).markMigrationSucceeded("admin");
    }

    @Test
    void rejectsDimensionMismatchBeforeWritingTarget() {
        VectorStoreMigrationRepository repository = mock(VectorStoreMigrationRepository.class);
        ElasticsearchVectorStore source = mock(ElasticsearchVectorStore.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreConfigService config = enabledMilvusConfig(2048);
        when(source.exportAll()).thenReturn(List.of(record(1)));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreMigration.class));
        VectorStoreMigrationService service = new VectorStoreMigrationService(repository, source, router, config);

        VectorStoreMigration failed = service.start("milvus", "admin");

        assertEquals(VectorStoreMigration.Status.FAILED, failed.getStatus());
        verify(router, org.mockito.Mockito.never()).upsertOnProvider(org.mockito.Mockito.anyString(), any());
    }

    private static VectorStoreConfigService enabledMilvusConfig() {
        return enabledMilvusConfig(2);
    }

    private static VectorStoreConfigService enabledMilvusConfig(int dimension) {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStoreConfigService.SettingsView defaults = VectorStoreConfigService.SettingsView.defaults();
        VectorStoreConfigService.ProviderView milvus = defaults.providers().get("milvus");
        milvus = new VectorStoreConfigService.ProviderView(milvus.provider(), milvus.displayName(), milvus.endpoint(),
                milvus.databaseName(), milvus.collectionName(), dimension, milvus.metricType(), true,
                false, milvus.credentialMasked());
        when(config.getSettings()).thenReturn(new VectorStoreConfigService.SettingsView(
                Map.of("es", defaults.providers().get("es"), "milvus", milvus),
                new VectorStoreConfigService.RuntimeState("es", "es", false, null, "IDLE")));
        return config;
    }

    private static VectorRecord record(int chunk) {
        return new VectorRecord("f:" + chunk + ":m", "f", chunk, "text", null, null,
                new float[]{0.1f, 0.2f}, "m", 2, "u", null, true);
    }
}
