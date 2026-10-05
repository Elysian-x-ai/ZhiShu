package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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
            validateSourceCompatibility(targetView, records);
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
            validateTarget(target, records);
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
            return migration;
        }
    }

    public VectorStoreMigration get(long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("迁移记录不存在: " + id));
    }

    /** Resumes a failed migration from its persisted checkpoint. */
    @Transactional(noRollbackFor = RuntimeException.class)
    public VectorStoreMigration retry(long id, String updatedBy) {
        VectorStoreMigration migration = get(id);
        if (migration.getStatus() == VectorStoreMigration.Status.SUCCEEDED) {
            return migration;
        }
        if (migration.getStatus() == VectorStoreMigration.Status.RUNNING) {
            throw new IllegalStateException("迁移任务正在运行: " + id);
        }
        String target = migration.getTargetProvider();
        VectorStoreConfigService.ProviderView targetView = configService.getSettings().providers().get(target);
        if (targetView == null || !targetView.enabled()) {
            throw new IllegalArgumentException("目标向量库未启用: " + target);
        }
        VectorStoreHealth health = router.healthByProvider().get(target);
        if (health == null || health.status() != VectorStoreHealth.Status.HEALTHY) {
            throw new IllegalStateException("目标向量库健康检查未通过: " + target);
        }
        migration.setStatus(VectorStoreMigration.Status.RUNNING);
        repository.save(migration);
        try {
            List<VectorRecord> records = elasticsearchVectorStore.exportAll();
            validateSourceCompatibility(targetView, records);
            long checkpoint = Math.max(0L, migration.getCheckpoint());
            migration.setTotalCount(records.size());
            for (int offset = (int) Math.min(checkpoint, records.size()); offset < records.size(); offset += 256) {
                List<VectorRecord> batch = records.subList(offset, Math.min(offset + 256, records.size()));
                router.upsertOnProvider(target, batch);
                migration.setSuccessCount(migration.getSuccessCount() + batch.size());
                migration.setCheckpoint(offset + batch.size());
                repository.save(migration);
            }
            validateTarget(target, records);
            migration.setStatus(VectorStoreMigration.Status.SUCCEEDED);
            migration.setLastError(null);
            repository.save(migration);
            configService.markMigrationSucceeded(updatedBy);
            return migration;
        } catch (RuntimeException failure) {
            migration.setStatus(VectorStoreMigration.Status.FAILED);
            migration.setFailedCount(Math.max(1L, migration.getTotalCount() - migration.getSuccessCount()));
            migration.setLastError(failure.getMessage());
            repository.save(migration);
            return migration;
        }
    }

    private void validateTarget(String target, List<VectorRecord> records) {
        Map<String, VectorStoreHealth> healthByProvider = router.healthByProvider();
        VectorStoreHealth health = healthByProvider == null ? null : healthByProvider.get(target);
        if (health == null || health.status() != VectorStoreHealth.Status.HEALTHY) {
            throw new IllegalStateException("迁移校验失败：目标向量库不可用");
        }
        Map<String, Long> sourceCounts = records.stream().collect(Collectors.groupingBy(VectorRecord::fileMd5,
                Collectors.counting()));
        for (VectorRecord record : records) {
            if (record.vector() == null || record.vector().length != record.dimension()) {
                throw new IllegalStateException("迁移校验失败：向量维度不一致");
            }
            if (record.fileMd5() == null || record.fileMd5().isBlank() || record.textContent() == null) {
                throw new IllegalStateException("迁移校验失败：引用字段不完整");
            }
        }
        for (Map.Entry<String, Long> entry : sourceCounts.entrySet()) {
            if (router.countOnProvider(target, entry.getKey()) < entry.getValue()) {
                throw new IllegalStateException("迁移校验失败：目标向量库记录数不足");
            }
        }
    }

    private void validateSourceCompatibility(VectorStoreConfigService.ProviderView target,
                                             List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Set<Integer> dimensions = records.stream().map(VectorRecord::dimension).collect(Collectors.toSet());
        if (dimensions.size() != 1 || !dimensions.contains(target.dimension())) {
            throw new IllegalStateException("迁移需要重新生成向量：目标维度与 ES 向量不一致");
        }
        Set<String> modelVersions = records.stream().map(VectorRecord::modelVersion).collect(Collectors.toSet());
        if (modelVersions.size() != 1) {
            throw new IllegalStateException("迁移需要重新生成向量：ES 中存在多个模型版本");
        }
    }
}
