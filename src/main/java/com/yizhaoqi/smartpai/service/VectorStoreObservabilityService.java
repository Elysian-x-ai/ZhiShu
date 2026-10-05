package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Aggregates vector-store health and routing metrics for an admin-facing view. */
@Service
public class VectorStoreObservabilityService {
    private final VectorStoreRouter router;
    private final VectorStoreSyncTaskService syncTaskService;
    private final VectorStoreMigrationRepository migrationRepository;
    private final VectorStoreMetrics metrics;

    public VectorStoreObservabilityService(VectorStoreRouter router,
                                           VectorStoreSyncTaskService syncTaskService,
                                           VectorStoreMigrationRepository migrationRepository,
                                           VectorStoreMetrics metrics) {
        this.router = router;
        this.syncTaskService = syncTaskService;
        this.migrationRepository = migrationRepository;
        this.metrics = metrics;
    }

    public Snapshot snapshot() {
        Map<String, VectorStoreHealth> providers = new LinkedHashMap<>(router.healthByProvider());
        VectorStoreMigration migration = migrationRepository.findTopByOrderByUpdatedAtDesc().orElse(null);
        VectorStoreMetrics.MigrationProgress migrationProgress = migration == null ? null
                : new VectorStoreMetrics.MigrationProgress(migration.getTotalCount(), migration.getCheckpoint(),
                migration.getFailedCount(), migration.getStatus().name());
        return new Snapshot(providers, syncTaskService.pendingCount(), migrationProgress, metrics.snapshot());
    }

    public record Snapshot(Map<String, VectorStoreHealth> providers,
                            long pendingSyncTasks,
                            VectorStoreMetrics.MigrationProgress migration,
                            VectorStoreMetrics.Snapshot metrics) {
    }
}
