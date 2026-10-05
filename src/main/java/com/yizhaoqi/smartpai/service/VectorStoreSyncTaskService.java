package com.yizhaoqi.smartpai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yizhaoqi.smartpai.model.VectorStoreSyncTask;
import com.yizhaoqi.smartpai.repository.VectorStoreSyncTaskRepository;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Owns durable, idempotent retries for secondary vector-store writes. */
@Service
public class VectorStoreSyncTaskService {
    private static final int MAX_RETRIES = 10;
    private static final long MAX_BACKOFF_MINUTES = 60;

    private final VectorStoreSyncTaskRepository repository;
    private final VectorStoreRouter router;
    private final ObjectMapper objectMapper;
    private final VectorStoreMetrics metrics;
    private final Map<String, VectorStoreSyncTask> inFlight = new ConcurrentHashMap<>();

    public VectorStoreSyncTaskService(VectorStoreSyncTaskRepository repository,
                                     VectorStoreRouter router,
                                     ObjectMapper objectMapper) {
        this(repository, router, objectMapper, new VectorStoreMetrics());
    }

    @Autowired
    public VectorStoreSyncTaskService(VectorStoreSyncTaskRepository repository,
                                     VectorStoreRouter router,
                                     ObjectMapper objectMapper,
                                     VectorStoreMetrics metrics) {
        this.repository = repository;
        this.router = router;
        this.objectMapper = objectMapper;
        this.metrics = metrics == null ? new VectorStoreMetrics() : metrics;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public synchronized VectorStoreSyncTask enqueueUpsert(String fileMd5, List<VectorRecord> records,
                                                          String sourceProvider, String targetProvider,
                                                          Throwable failure) {
        List<VectorRecord> safeRecords = records == null ? List.of() : List.copyOf(records);
        List<VectorRecord> eligibleRecords = recordsAfterDelete(fileMd5, targetProvider, safeRecords);
        String key = idempotencyKey(VectorStoreSyncTask.OperationType.UPSERT, targetProvider,
                eligibleRecords.stream().map(VectorRecord::id).sorted().toList());
        if (eligibleRecords.isEmpty() && !safeRecords.isEmpty()) {
            VectorStoreSyncTask suppressed = buildTask(key, fileMd5, null, List.of(), sourceProvider,
                    targetProvider, VectorStoreSyncTask.OperationType.UPSERT,
                    new IllegalStateException("suppressed by a newer delete operation"));
            suppressed.setStatus(VectorStoreSyncTask.Status.CANCELLED);
            suppressed.setNextRetryAt(null);
            return suppressed;
        }
        VectorStoreSyncTask task = enqueue(key, fileMd5, null, eligibleRecords, sourceProvider, targetProvider,
                VectorStoreSyncTask.OperationType.UPSERT, failure);
        return reconcileUpsertAfterEnqueue(task, fileMd5, targetProvider, eligibleRecords);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public synchronized VectorStoreSyncTask enqueueDelete(String fileMd5, String userId,
                                                          String sourceProvider, String targetProvider,
                                                          Throwable failure) {
        String key = idempotencyKey(VectorStoreSyncTask.OperationType.DELETE, targetProvider,
                List.of(fileMd5, userId == null ? "" : userId));
        VectorStoreSyncTask task = enqueue(key, fileMd5, userId, List.of(), sourceProvider, targetProvider,
                VectorStoreSyncTask.OperationType.DELETE, failure);
        // Persist the delete tombstone before cancelling stale UPSERT rows. This
        // lets another application instance observe the ordering through the DB.
        cancelPendingUpserts(fileMd5, userId, targetProvider);
        return task;
    }

    /** Testable constructor helper and the single idempotency boundary for persisted tasks. */
    public VectorStoreSyncTask newUpsertTask(String fileMd5, List<VectorRecord> records,
                                             String sourceProvider, String targetProvider,
                                             Throwable failure) {
        return buildTask(idempotencyKey(VectorStoreSyncTask.OperationType.UPSERT, targetProvider,
                        records == null ? List.of() : records.stream().map(VectorRecord::id).sorted().toList()),
                fileMd5, null, records == null ? List.of() : records, sourceProvider, targetProvider,
                VectorStoreSyncTask.OperationType.UPSERT, failure);
    }

    @Transactional
    @Scheduled(fixedDelayString = "${vector-store.sync.retry-delay-ms:30000}")
    public synchronized void retryDueTasks() {
        for (VectorStoreSyncTask task : repository.findDueTasks(LocalDateTime.now())) {
            retry(task);
        }
    }

    public long pendingCount() {
        return repository.countByStatus(VectorStoreSyncTask.Status.PENDING);
    }

    private VectorStoreSyncTask enqueue(String key, String fileMd5, String userId,
                                       List<VectorRecord> records, String sourceProvider,
                                       String targetProvider, VectorStoreSyncTask.OperationType operation,
                                       Throwable failure) {
        VectorStoreSyncTask memoryTask = inFlight.get(key);
        if (memoryTask != null) {
            if (operation == VectorStoreSyncTask.OperationType.UPSERT
                    && memoryTask.getStatus() == VectorStoreSyncTask.Status.CANCELLED) {
                return memoryTask;
            }
            if (isTerminal(memoryTask)) {
                inFlight.remove(key, memoryTask);
                key = nextGenerationKey(key);
            } else {
                if (operation == VectorStoreSyncTask.OperationType.UPSERT) {
                    refreshPayload(memoryTask, fileMd5, userId, records);
                }
                updateFailure(memoryTask, failure);
                return memoryTask;
            }
        }
        VectorStoreSyncTask existing = repository.findByIdempotencyKey(key).orElse(null);
        if (existing != null) {
            if (operation == VectorStoreSyncTask.OperationType.UPSERT
                    && existing.getStatus() == VectorStoreSyncTask.Status.CANCELLED) {
                return existing;
            }
            if (isTerminal(existing)) {
                key = nextGenerationKey(key);
            } else {
                inFlight.putIfAbsent(key, existing);
                if (operation == VectorStoreSyncTask.OperationType.UPSERT) {
                    refreshPayload(existing, fileMd5, userId, records);
                }
                updateFailure(existing, failure);
                return existing;
            }
        }
        VectorStoreSyncTask task = buildTask(key, fileMd5, userId, records, sourceProvider,
                targetProvider, operation, failure);
        metrics.recordSyncEnqueued(targetProvider);
        inFlight.putIfAbsent(key, task);
        VectorStoreSyncTask stored = saveWithCollisionRecovery(task);
        if (operation == VectorStoreSyncTask.OperationType.DELETE) {
            // Make the tombstone visible before another instance scans and
            // cancels stale upserts. Without an explicit flush the INSERT may
            // remain deferred until transaction commit, leaving a race window.
            repository.flush();
        }
        inFlight.put(key, stored);
        return stored;
    }

    private VectorStoreSyncTask reconcileUpsertAfterEnqueue(VectorStoreSyncTask task,
                                                            String fileMd5,
                                                            String targetProvider,
                                                            List<VectorRecord> records) {
        if (task == null || task.getStatus() != VectorStoreSyncTask.Status.PENDING
                || records == null || records.isEmpty()) {
            return task;
        }
        List<VectorRecord> current = recordsAfterDelete(fileMd5, targetProvider, records);
        if (current.size() == records.size()) {
            return task;
        }
        if (current.isEmpty()) {
            cancelTask(task);
            return task;
        }
        refreshPayload(task, fileMd5, null, current);
        repository.save(task);
        return task;
    }

    private VectorStoreSyncTask saveWithCollisionRecovery(VectorStoreSyncTask task) {
        try {
            return repository.save(task);
        } catch (DataIntegrityViolationException conflict) {
            return repository.findByIdempotencyKey(task.getIdempotencyKey())
                    .orElseThrow(() -> conflict);
        }
    }

    private boolean isTerminal(VectorStoreSyncTask task) {
        return task.getStatus() == VectorStoreSyncTask.Status.SUCCEEDED
                || task.getStatus() == VectorStoreSyncTask.Status.FAILED;
    }

    private String nextGenerationKey(String key) {
        return key + ":generation:" + UUID.randomUUID();
    }

    private VectorStoreSyncTask buildTask(String key, String fileMd5, String userId,
                                          List<VectorRecord> records, String sourceProvider,
                                          String targetProvider, VectorStoreSyncTask.OperationType operation,
                                          Throwable failure) {
        VectorStoreSyncTask task = new VectorStoreSyncTask();
        task.setIdempotencyKey(key);
        task.setOperationType(operation);
        task.setFileMd5(fileMd5);
        task.setUserId(userId);
        task.setSourceProvider(normalize(sourceProvider));
        task.setTargetProvider(normalize(targetProvider));
        task.setRetryCount(0);
        task.setMaxRetries(MAX_RETRIES);
        task.setStatus(VectorStoreSyncTask.Status.PENDING);
        task.setLastError(message(failure));
        task.setNextRetryAt(LocalDateTime.now());
        task.setChunkIdsJson(writeJson(records.stream().map(VectorRecord::chunkId).toList()));
        task.setRecordsJson(writeJson(records));
        return task;
    }

    private void retry(VectorStoreSyncTask task) {
        if (task.getStatus() != VectorStoreSyncTask.Status.PENDING) {
            return;
        }
        List<VectorRecord> records = task.getOperationType() == VectorStoreSyncTask.OperationType.UPSERT
                ? readRecords(task.getRecordsJson()) : List.of();
        Long deleteWatermark = null;
        if (task.getOperationType() == VectorStoreSyncTask.OperationType.UPSERT) {
            List<VectorStoreSyncTask> deletes = latestDeletes(task.getFileMd5(), task.getTargetProvider());
            deleteWatermark = deletes.isEmpty() || deletes.get(0).getId() == null ? null : deletes.get(0).getId();
            if (task.getId() != null && deleteWatermark != null && deleteWatermark > task.getId()) {
                records = records.stream().filter(record -> deletes.stream().noneMatch(delete ->
                        delete.getId() > task.getId() && affectsRecord(delete, record))).toList();
                if (records.isEmpty()) {
                    cancelTask(task);
                    return;
                }
            }
        }
        task.setStatus(VectorStoreSyncTask.Status.RUNNING);
        try {
            if (task.getOperationType() == VectorStoreSyncTask.OperationType.UPSERT) {
                router.upsertOnProvider(task.getTargetProvider(), records);
                reconcileDeletesAfterUpsert(task, records, deleteWatermark);
            } else {
                router.deleteOnProvider(task.getTargetProvider(), task.getFileMd5(), task.getUserId());
            }
            task.setStatus(VectorStoreSyncTask.Status.SUCCEEDED);
            metrics.recordSyncSucceeded(task.getTargetProvider());
            task.setLastError(null);
            task.setNextRetryAt(null);
        } catch (RuntimeException failure) {
            int retryCount = task.getRetryCount() + 1;
            task.setRetryCount(retryCount);
            task.setLastError(appendError(task.getLastError(), failure));
            metrics.recordSyncFailed(task.getTargetProvider());
            if (isPermanentFailure(failure) || retryCount >= task.getMaxRetries()) {
                task.setStatus(VectorStoreSyncTask.Status.FAILED);
                task.setNextRetryAt(null);
            } else {
                task.setStatus(VectorStoreSyncTask.Status.PENDING);
                long backoff = Math.min(MAX_BACKOFF_MINUTES, 1L << Math.min(retryCount - 1, 6));
                task.setNextRetryAt(LocalDateTime.now().plusMinutes(backoff));
            }
        }
        repository.save(task);
        inFlight.remove(task.getIdempotencyKey(), task);
    }

    private void cancelPendingUpserts(String fileMd5, String userId, String targetProvider) {
        if (fileMd5 == null || fileMd5.isBlank() || targetProvider == null || targetProvider.isBlank()) {
            return;
        }
        List<VectorStoreSyncTask> pending = repository
                .findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(fileMd5, normalize(targetProvider),
                        VectorStoreSyncTask.OperationType.UPSERT,
                        Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING));
        for (VectorStoreSyncTask task : pending) {
            if (userId != null && !userId.isBlank()) {
                List<VectorRecord> remaining = readRecords(task.getRecordsJson()).stream()
                        .filter(record -> !userId.equals(record.userId()))
                        .toList();
                if (!remaining.isEmpty()) {
                    cancelTask(task);
                    String replacementKey = idempotencyKey(VectorStoreSyncTask.OperationType.UPSERT,
                            task.getTargetProvider(), remaining.stream().map(VectorRecord::id).sorted().toList());
                    VectorStoreSyncTask replacement = buildTask(replacementKey, task.getFileMd5(), null, remaining,
                            task.getSourceProvider(), task.getTargetProvider(),
                            VectorStoreSyncTask.OperationType.UPSERT,
                            new IllegalStateException("recreated after user-scoped delete"));
                    replacement.setRetryCount(task.getRetryCount());
                    inFlight.put(replacementKey, replacement);
                    saveWithCollisionRecovery(replacement);
                    continue;
                }
            }
            cancelTask(task);
        }
    }

    private void cancelTask(VectorStoreSyncTask task) {
        task.setStatus(VectorStoreSyncTask.Status.CANCELLED);
        task.setNextRetryAt(null);
        task.setLastError(appendError(task.getLastError(),
                new IllegalStateException("cancelled by a newer delete operation")));
        repository.save(task);
        inFlight.remove(task.getIdempotencyKey(), task);
    }

    private List<VectorRecord> recordsAfterDelete(String fileMd5, String targetProvider,
                                                  List<VectorRecord> records) {
        if (records.isEmpty() || fileMd5 == null || fileMd5.isBlank()
                || targetProvider == null || targetProvider.isBlank()) {
            return records;
        }
        List<VectorStoreSyncTask> deletes = repository.findActiveDeletes(fileMd5, normalize(targetProvider),
                VectorStoreSyncTask.OperationType.DELETE,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING));
        if (deletes == null || deletes.isEmpty()) {
            return records;
        }
        return records.stream().filter(record -> deletes.stream().noneMatch(delete ->
                delete.getUserId() == null || delete.getUserId().isBlank()
                || delete.getUserId().equals(record.userId()))).toList();
    }

    private void reconcileDeletesAfterUpsert(VectorStoreSyncTask task, List<VectorRecord> records,
                                             Long deleteWatermark) {
        List<VectorStoreSyncTask> deletes = latestDeletes(task.getFileMd5(), task.getTargetProvider());
        if (deletes == null || deletes.isEmpty()) {
            return;
        }
        for (VectorStoreSyncTask delete : deletes) {
            if (delete.getId() == null || (deleteWatermark != null && delete.getId() <= deleteWatermark)) {
                continue;
            }
            if (delete.getUserId() == null || delete.getUserId().isBlank()) {
                router.deleteOnProvider(task.getTargetProvider(), task.getFileMd5(), null);
            } else if (records.stream().anyMatch(record -> delete.getUserId().equals(record.userId()))) {
                router.deleteOnProvider(task.getTargetProvider(), task.getFileMd5(), delete.getUserId());
            }
        }
    }

    private List<VectorStoreSyncTask> latestDeletes(String fileMd5, String targetProvider) {
        if (fileMd5 == null || fileMd5.isBlank() || targetProvider == null || targetProvider.isBlank()) {
            return List.of();
        }
        List<VectorStoreSyncTask> deletes = repository.findLatestDeletes(fileMd5, normalize(targetProvider),
                VectorStoreSyncTask.OperationType.DELETE);
        return deletes == null ? List.of() : deletes;
    }

    private boolean affectsRecord(VectorStoreSyncTask delete, VectorRecord record) {
        return delete.getUserId() == null || delete.getUserId().isBlank()
                || delete.getUserId().equals(record.userId());
    }

    private void refreshPayload(VectorStoreSyncTask task, String fileMd5, String userId,
                                List<VectorRecord> records) {
        List<VectorRecord> safeRecords = records == null ? List.of() : List.copyOf(records);
        task.setFileMd5(fileMd5);
        task.setUserId(userId);
        task.setChunkIdsJson(writeJson(safeRecords.stream().map(VectorRecord::chunkId).toList()));
        task.setRecordsJson(writeJson(safeRecords));
    }

    private List<VectorRecord> readRecords(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("同步任务向量记录损坏", e);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("无法序列化向量同步任务", e);
        }
    }

    private void updateFailure(VectorStoreSyncTask task, Throwable failure) {
        if (task.getStatus() == VectorStoreSyncTask.Status.SUCCEEDED) {
            return;
        }
        task.setStatus(VectorStoreSyncTask.Status.PENDING);
        task.setLastError(appendError(task.getLastError(), failure));
        task.setNextRetryAt(LocalDateTime.now());
        repository.save(task);
    }

    private boolean isPermanentFailure(Throwable failure) {
        String text = message(failure).toLowerCase();
        return failure instanceof IllegalArgumentException
                || text.contains("dimension")
                || text.contains("schema")
                || text.contains("invalid vector");
    }

    private String message(Throwable failure) {
        if (failure == null) {
            return null;
        }
        String text = failure.getMessage();
        return text == null || text.isBlank() ? failure.getClass().getSimpleName() : text;
    }

    private String appendError(String original, Throwable failure) {
        String latest = message(failure);
        if (latest == null || latest.isBlank()) {
            return original;
        }
        if (original == null || original.isBlank() || original.contains(latest)) {
            return original == null || original.isBlank() ? latest : original;
        }
        String combined = original + " | latest: " + latest;
        return combined.length() <= 2000 ? combined : combined.substring(combined.length() - 2000);
    }

    private String normalize(String provider) {
        if (provider == null || provider.isBlank()) {
            throw new IllegalArgumentException("provider 不能为空");
        }
        return provider.trim().toLowerCase();
    }

    public static String idempotencyKey(VectorStoreSyncTask.OperationType operation,
                                        String targetProvider, List<String> stableIds) {
        String payload = operation.name() + "|" + targetProvider.trim().toLowerCase() + "|"
                + stableIds.stream().sorted().collect(Collectors.joining(","));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
