package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.client.EmbeddingClient;
import com.yizhaoqi.smartpai.model.DocumentVector;
import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import com.yizhaoqi.smartpai.repository.DocumentVectorRepository;
import com.yizhaoqi.smartpai.repository.VectorStoreMigrationRepository;
import com.yizhaoqi.smartpai.vector.ElasticsearchVectorStore;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import com.yizhaoqi.smartpai.vector.VectorStoreId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/** Migrates an existing ES vector payload into a configured target adapter. */
@Service
public class VectorStoreMigrationService {
    private final VectorStoreMigrationRepository repository;
    private final ElasticsearchVectorStore elasticsearchVectorStore;
    private final VectorStoreRouter router;
    private final VectorStoreConfigService configService;
    private final DocumentVectorRepository documentVectorRepository;
    private final EmbeddingClient embeddingClient;
    private final VectorStoreMetrics metrics;
    private final VectorStoreMigrationAclValidator aclValidator;
    private final Executor migrationExecutor;
    private final Object migrationLock = new Object();

    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService) {
        this(repository, elasticsearchVectorStore, router, configService, null, null, new VectorStoreMetrics());
    }

    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService,
                                       DocumentVectorRepository documentVectorRepository,
                                       EmbeddingClient embeddingClient) {
        this(repository, elasticsearchVectorStore, router, configService, documentVectorRepository, embeddingClient,
                new VectorStoreMetrics(), Runnable::run);
    }

    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService,
                                       DocumentVectorRepository documentVectorRepository,
                                       EmbeddingClient embeddingClient,
                                       VectorStoreMetrics metrics) {
        this(repository, elasticsearchVectorStore, router, configService, documentVectorRepository, embeddingClient,
                metrics, Runnable::run);
    }

    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService,
                                       DocumentVectorRepository documentVectorRepository,
                                       EmbeddingClient embeddingClient,
                                       VectorStoreMetrics metrics,
                                       @Qualifier("vectorMigrationExecutor") Executor migrationExecutor) {
        this(repository, elasticsearchVectorStore, router, configService, documentVectorRepository,
                embeddingClient, metrics, migrationExecutor, null);
    }

    @Autowired
    public VectorStoreMigrationService(VectorStoreMigrationRepository repository,
                                       ElasticsearchVectorStore elasticsearchVectorStore,
                                       VectorStoreRouter router,
                                       VectorStoreConfigService configService,
                                       DocumentVectorRepository documentVectorRepository,
                                       EmbeddingClient embeddingClient,
                                       VectorStoreMetrics metrics,
                                       @Qualifier("vectorMigrationExecutor") Executor migrationExecutor,
                                       VectorStoreMigrationAclValidator aclValidator) {
        this.repository = repository;
        this.elasticsearchVectorStore = elasticsearchVectorStore;
        this.router = router;
        this.configService = configService;
        this.documentVectorRepository = documentVectorRepository;
        this.embeddingClient = embeddingClient;
        this.metrics = metrics == null ? new VectorStoreMetrics() : metrics;
        this.migrationExecutor = migrationExecutor == null ? Runnable::run : migrationExecutor;
        this.aclValidator = aclValidator;
    }

    @Transactional(noRollbackFor = RuntimeException.class)
    public VectorStoreMigration start(String targetProvider, String updatedBy) {
        synchronized (migrationLock) {
            rejectExistingRun();
            VectorStoreMigration migration = createMigration(targetProvider);
            return executeMigration(migration, updatedBy);
        }
    }

    /** Starts a durable migration and returns immediately for the admin API. */
    public VectorStoreMigration startAsync(String targetProvider, String updatedBy) {
        synchronized (migrationLock) {
            rejectExistingRun();
            VectorStoreMigration migration = createMigration(targetProvider);
            migration.setStatus(VectorStoreMigration.Status.PENDING);
            migration = repository.save(migration);
            Long migrationId = migration.getId();
            if (migrationId == null) {
                throw new IllegalStateException("迁移任务保存后缺少 ID");
            }
            VectorStoreMigration persisted = migration;
            migrationExecutor.execute(() -> runAsyncMigration(persisted.getId(), updatedBy));
            return persisted;
        }
    }

    private void runAsyncMigration(long migrationId, String updatedBy) {
        try {
            synchronized (migrationLock) {
                VectorStoreMigration migration = get(migrationId);
                if (migration.getStatus() != VectorStoreMigration.Status.PENDING) {
                    return;
                }
                migration.setStatus(VectorStoreMigration.Status.RUNNING);
                repository.save(migration);
                executeMigration(migration, updatedBy);
            }
        } catch (RuntimeException failure) {
            // The worker must never terminate silently; if loading the row itself
            // failed there is no durable object available to update.
        }
    }

    private VectorStoreMigration executeMigration(VectorStoreMigration migration, String updatedBy) {
        String target = migration.getTargetProvider();
        VectorStoreConfigService.ProviderView targetView = configService.getSettings().providers().get(target);
        if (targetView == null || !targetView.enabled()) {
            migration.setStatus(VectorStoreMigration.Status.FAILED);
            migration.setLastError("目标向量库未启用: " + target);
            return repository.save(migration);
        }
        if (migration.getStatus() == VectorStoreMigration.Status.PENDING) {
            migration.setStatus(VectorStoreMigration.Status.RUNNING);
        }
        try {
            List<VectorRecord> records = loadRecordsForTarget(targetView);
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
            if (aclValidator != null) {
                aclValidator.validate(target, records);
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
            return migration;
        }
    }

    private VectorStoreMigration createMigration(String targetProvider) {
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
        migration.setStatus(VectorStoreMigration.Status.PENDING);
        return repository.save(migration);
    }

    private void rejectExistingRun() {
        rejectExistingRunExcept(null);
    }

    private void rejectExistingRunExcept(Long allowedId) {
        VectorStoreMigration running = repository.findFirstByStatusInOrderByCreatedAtAsc(
                Set.of(VectorStoreMigration.Status.PENDING, VectorStoreMigration.Status.RUNNING));
        if (running != null && (allowedId == null || !allowedId.equals(running.getId()))) {
            throw new IllegalStateException("已有迁移任务正在运行: " + running.getId());
        }
    }

    public VectorStoreMigration get(long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("迁移记录不存在: " + id));
    }

    /** Resumes a failed migration from its persisted checkpoint. */
    @Transactional(noRollbackFor = RuntimeException.class)
    public VectorStoreMigration retry(long id, String updatedBy) {
        synchronized (migrationLock) {
            rejectExistingRunExcept(id);
            return retryInternal(id, updatedBy);
        }
    }

    private VectorStoreMigration retryInternal(long id, String updatedBy) {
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
            List<VectorRecord> records = loadRecordsForTarget(targetView);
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
            if (aclValidator != null) {
                aclValidator.validate(target, records);
            }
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

    private List<VectorRecord> loadRecordsForTarget(VectorStoreConfigService.ProviderView target) {
        List<VectorRecord> sourceRecords = elasticsearchVectorStore.exportAll();
        if (requiresReembedding(target, sourceRecords)) {
            return reembedFromMySql(target);
        }
        validateSourceCompatibility(target, sourceRecords);
        return sourceRecords;
    }

    private boolean requiresReembedding(VectorStoreConfigService.ProviderView target,
                                        List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return false;
        }
        if (records.stream().anyMatch(record -> record.dimension() != target.dimension())) {
            return true;
        }
        String targetModelVersion = target.modelVersion();
        return targetModelVersion != null && !targetModelVersion.isBlank()
                && records.stream().anyMatch(record -> !targetModelVersion.equals(record.modelVersion()));
    }

    private List<VectorRecord> reembedFromMySql(VectorStoreConfigService.ProviderView target) {
        if (documentVectorRepository == null || embeddingClient == null) {
            throw new IllegalStateException("目标模型或维度变化，需要配置文档仓库和 Embedding 客户端以执行重嵌入");
        }
        String targetModelVersion = target.modelVersion();
        if (targetModelVersion == null || targetModelVersion.isBlank()) {
            throw new IllegalStateException("目标向量库缺少 modelVersion，无法执行重嵌入");
        }
        List<DocumentVector> documents = documentVectorRepository.findAll();
        if (documents == null || documents.isEmpty()) {
            throw new IllegalStateException("目标模型或维度变化，但 MySQL 中没有可重嵌入的文档分块");
        }
        List<VectorRecord> result = new java.util.ArrayList<>(documents.size());
        final int batchSize = 100;
        for (int offset = 0; offset < documents.size(); offset += batchSize) {
            List<DocumentVector> batch = documents.subList(offset, Math.min(offset + batchSize, documents.size()));
            List<String> texts = batch.stream().map(DocumentVector::getTextContent).toList();
            EmbeddingClient.EmbeddingUsageResult embedding = embeddingClient.embedForModelVersion(
                    texts, "vector-migration", targetModelVersion);
            if (embedding == null || embedding.vectors() == null || embedding.vectors().size() != batch.size()) {
                throw new IllegalStateException("重嵌入返回数量与文档分块数量不一致");
            }
            if (embedding.modelVersion() != null && !targetModelVersion.equals(embedding.modelVersion())) {
                throw new IllegalStateException("重嵌入返回模型版本与目标配置不一致");
            }
            for (int index = 0; index < batch.size(); index++) {
                DocumentVector document = batch.get(index);
                String id = VectorStoreId.stableId(document.getFileMd5(), document.getChunkId(), targetModelVersion);
                result.add(new VectorRecord(id, document.getFileMd5(), document.getChunkId(), document.getTextContent(),
                        document.getPageNumber(), document.getAnchorText(), embedding.vectors().get(index),
                        targetModelVersion, target.dimension(), document.getUserId(), document.getOrgTag(),
                        document.isPublic()));
            }
        }
        return result;
    }
}
