package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Migrates an existing ES vector payload into a configured target adapter. */
@Service
public class VectorStoreMigrationService {
    private final VectorStoreMigrationRepository repository;
    private final ElasticsearchVectorStore elasticsearchVectorStore;
    private final VectorStoreRouter router;
    private final VectorStoreConfigService configService;
    private final VectorStoreMetrics metrics;

    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService) {
        this(repository, elasticsearchVectorStore, router, configService, new VectorStoreMetrics());
    }

    @Autowired
    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService,
                                       VectorStoreMetrics metrics) {
        this.repository = repository;
        this.elasticsearchVectorStore = elasticsearchVectorStore;
        this.router = router;
        this.configService = configService;
        this.metrics = metrics == null ? new VectorStoreMetrics() : metrics;
    }

    @Transactional(noRollbackFor = RuntimeException.class)
    public VectorStoreMigration start(String targetProvider, String updatedBy) {
        String target = targetProvider == null ? "" : targetProvider.trim().toLowerCase();
        if (!VectorStoreConfigService.MILVUS.equals(target)) {
            throw new IllegalArgumentException("当前仅支持迁移到 Milvus");
        }
        VectorStoreConfigService.ProviderView targetView = configService.getSettings().providers().get(target);
        if (targetView == null || !targetView.enabled()) {
            throw new IllegalArgumentException("目标向量库未启用: " + target);
        }
        VectorStoreMigration migration = new VectorStoreMigration();
        migration.setSourceProvider(VectorStoreConfigService.ES);
        migration.setTargetProvider(target);
        migration.setStatus(VectorStoreMigration.Status.RUNNING);
        migration = repository.save(migration);
        try {
            List<VectorRecord> records = elasticsearchVectorStore.exportAll();
            migration.setTotalCount(records.size());
            migration.setCheckpoint(0);
            metrics.recordMigrationStarted(migration.getSourceProvider(), migration.getTargetProvider(), records.size());
            final int batchSize = 256;
            for (int offset = 0; offset < records.size(); offset += batchSize) {
                List<VectorRecord> batch = records.subList(offset, Math.min(offset + batchSize, records.size()));
                router.upsertOnProvider(target, batch);
                migration.setSuccessCount(migration.getSuccessCount() + batch.size());
                migration.setCheckpoint(offset + batch.size());
                metrics.recordMigrationProgress(migration.getSourceProvider(), migration.getTargetProvider(),
                        migration.getTotalCount(), migration.getCheckpoint(), migration.getFailedCount(),
                        migration.getStatus().name());
                repository.save(migration);
            }
            migration.setStatus(VectorStoreMigration.Status.SUCCEEDED);
            migration.setLastError(null);
            metrics.recordMigrationProgress(migration.getSourceProvider(), migration.getTargetProvider(),
                    migration.getTotalCount(), migration.getCheckpoint(), migration.getFailedCount(),
                    migration.getStatus().name());
            repository.save(migration);
            configService.markMigrationSucceeded(updatedBy);
            return migration;
        } catch (RuntimeException failure) {
            migration.setStatus(VectorStoreMigration.Status.FAILED);
            migration.setFailedCount(Math.max(1, migration.getTotalCount() - migration.getSuccessCount()));
            migration.setLastError(failure.getMessage());
            metrics.recordMigrationProgress(migration.getSourceProvider(), migration.getTargetProvider(),
                    migration.getTotalCount(), migration.getCheckpoint(), migration.getFailedCount(),
                    migration.getStatus().name());
            repository.save(migration);
            throw failure;
        }
    }

    public VectorStoreMigration get(long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("迁移记录不存在: " + id));
    }
}
