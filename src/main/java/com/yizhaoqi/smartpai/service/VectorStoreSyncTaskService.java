package com.yizhaoqi.smartpai.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yizhaoqi.smartpai.model.VectorStoreSyncTask;
import com.yizhaoqi.smartpai.repository.VectorStoreSyncTaskRepository;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    @Transactional
    public VectorStoreSyncTask enqueueUpsert(String fileMd5, List<VectorRecord> records,
                                             String sourceProvider, String targetProvider,
                                             Throwable failure) {
        List<VectorRecord> safeRecords = records == null ? List.of() : List.copyOf(records);
        String key = idempotencyKey(VectorStoreSyncTask.OperationType.UPSERT, targetProvider,
                safeRecords.stream().map(VectorRecord::id).sorted().toList());
        return enqueue(key, fileMd5, null, safeRecords, sourceProvider, targetProvider,
                VectorStoreSyncTask.OperationType.UPSERT, failure);
    }

    @Transactional
    public VectorStoreSyncTask enqueueDelete(String fileMd5, String userId,
                                             String sourceProvider, String targetProvider,
                                             Throwable failure) {
        cancelPendingUpserts(fileMd5, targetProvider);
        String key = idempotencyKey(VectorStoreSyncTask.OperationType.DELETE, targetProvider,
                List.of(fileMd5, userId == null ? "" : userId));
        return enqueue(key, fileMd5, userId, List.of(), sourceProvider, targetProvider,
                VectorStoreSyncTask.OperationType.DELETE, failure);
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
    public void retryDueTasks() {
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
            if (operation == VectorStoreSyncTask.OperationType.UPSERT) {
                refreshPayload(memoryTask, fileMd5, userId, records);
            }
            updateFailure(memoryTask, failure);
            return memoryTask;
        }
        VectorStoreSyncTask existing = repository.findByIdempotencyKey(key).orElse(null);
        if (existing != null) {
            inFlight.putIfAbsent(key, existing);
            if (operation == VectorStoreSyncTask.OperationType.UPSERT) {
                refreshPayload(existing, fileMd5, userId, records);
            }
            updateFailure(existing, failure);
            return existing;
        }
        VectorStoreSyncTask task = buildTask(key, fileMd5, userId, records, sourceProvider,
                targetProvider, operation, failure);
        metrics.recordSyncEnqueued(targetProvider);
        inFlight.putIfAbsent(key, task);
        VectorStoreSyncTask stored = repository.save(task);
        inFlight.put(key, stored);
        return stored;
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
        task.setStatus(VectorStoreSyncTask.Status.RUNNING);
        try {
            if (task.getOperationType() == VectorStoreSyncTask.OperationType.UPSERT) {
                router.upsertOnProvider(task.getTargetProvider(), readRecords(task.getRecordsJson()));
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

    private void cancelPendingUpserts(String fileMd5, String targetProvider) {
        if (fileMd5 == null || fileMd5.isBlank() || targetProvider == null || targetProvider.isBlank()) {
            return;
        }
        List<VectorStoreSyncTask> pending = repository
                .findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(fileMd5, normalize(targetProvider),
                        VectorStoreSyncTask.OperationType.UPSERT,
                        Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING));
        for (VectorStoreSyncTask task : pending) {
            task.setStatus(VectorStoreSyncTask.Status.FAILED);
            task.setNextRetryAt(null);
            task.setLastError(appendError(task.getLastError(),
                    new IllegalStateException("cancelled by a newer delete operation")));
            repository.save(task);
            inFlight.remove(task.getIdempotencyKey(), task);
        }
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
