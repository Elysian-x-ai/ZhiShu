package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.service.VectorStoreConfigService.SettingsView;
import com.yizhaoqi.smartpai.vector.VectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VectorStoreObservabilityServiceTest {
    @Test
    void snapshotContainsProviderHealthPendingTasksAndMigrationProgress() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        when(config.getSettings()).thenReturn(SettingsView.defaults());
        VectorStore es = mock(VectorStore.class);
        when(es.health()).thenReturn(VectorStoreHealth.healthy("ok"));
        VectorStore milvus = mock(VectorStore.class);
        when(milvus.health()).thenReturn(VectorStoreHealth.unavailable("down"));
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of("es", es, "milvus", milvus));
        VectorStoreSyncTaskService sync = mock(VectorStoreSyncTaskService.class);
        when(sync.pendingCount()).thenReturn(3L);
        VectorStoreMigration migration = new VectorStoreMigration();
        migration.setSourceProvider("es");
        migration.setTargetProvider("milvus");
        migration.setStatus(VectorStoreMigration.Status.RUNNING);
        migration.setTotalCount(10);
        migration.setCheckpoint(4);
        VectorStoreMigrationRepository repository = mock(VectorStoreMigrationRepository.class);
        when(repository.findTopByOrderByUpdatedAtDesc()).thenReturn(Optional.of(migration));

        VectorStoreObservabilityService service = new VectorStoreObservabilityService(router, sync, repository,
                new VectorStoreMetrics());
        VectorStoreObservabilityService.Snapshot snapshot = service.snapshot();

        assertEquals(VectorStoreHealth.Status.HEALTHY, snapshot.providers().get("es").status());
        assertEquals(VectorStoreHealth.Status.UNAVAILABLE, snapshot.providers().get("milvus").status());
        assertEquals(3L, snapshot.pendingSyncTasks());
        assertEquals(40, snapshot.migration().progressPercent());
    }
}
