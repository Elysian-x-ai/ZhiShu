package com.yizhaoqi.smartpai.service;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight in-process metrics for the vector-store routing boundary.
 *
 * <p>The project does not depend on an external metrics registry yet. Keeping the
 * counters here makes the important operational signals available to an admin
 * endpoint or a future Micrometer adapter without coupling vector stores to a
 * particular monitoring vendor.</p>
 */
@Service
public class VectorStoreMetrics {
    private final Map<String, OperationCounter> operations = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> fallbacks = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> dualWriteFailures = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> syncEnqueued = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> syncSucceeded = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> syncFailed = new ConcurrentHashMap<>();
    private final Map<String, MigrationProgress> migrations = new ConcurrentHashMap<>();
    private final Map<String, ResultCounter> resultCounters = new ConcurrentHashMap<>();
    private final Map<String, Double> resultOverlap = new ConcurrentHashMap<>();

    public void recordOperation(String provider, String operation, Duration duration, boolean success) {
        String key = normalize(provider) + ":" + normalize(operation);
        OperationCounter counter = operations.computeIfAbsent(key, ignored -> new OperationCounter());
        counter.calls.incrementAndGet();
        if (!success) {
            counter.failures.incrementAndGet();
        }
        if (duration != null) {
            counter.totalNanos.addAndGet(Math.max(0L, duration.toNanos()));
        }
    }

    public void recordFallback(String fromProvider, String toProvider) {
        increment(fallbacks, routeKey(fromProvider, toProvider));
    }

    public void recordDualWriteFailure(String sourceProvider, String targetProvider) {
        increment(dualWriteFailures, routeKey(sourceProvider, targetProvider));
    }

    public void recordSyncEnqueued(String targetProvider) {
        increment(syncEnqueued, normalize(targetProvider));
    }

    public void recordSyncSucceeded(String targetProvider) {
        increment(syncSucceeded, normalize(targetProvider));
    }

    public void recordSyncFailed(String targetProvider) {
        increment(syncFailed, normalize(targetProvider));
    }

    public void recordMigrationStarted(String sourceProvider, String targetProvider, long totalCount) {
        recordMigrationProgress(sourceProvider, targetProvider, totalCount, 0L, 0L, "RUNNING");
    }

    public void recordMigrationProgress(String sourceProvider, String targetProvider,
                                        long totalCount, long checkpoint, long failedCount, String status) {
        String key = routeKey(sourceProvider, targetProvider);
        migrations.put(key, new MigrationProgress(Math.max(0L, totalCount), Math.max(0L, checkpoint),
                Math.max(0L, failedCount), status == null ? "UNKNOWN" : status));
    }

    public void recordResult(String provider, String mode, int resultCount) {
        ResultCounter counter = resultCounters.computeIfAbsent(
                normalize(provider) + ":" + normalize(mode), ignored -> new ResultCounter());
        counter.calls.incrementAndGet();
        if (resultCount <= 0) {
            counter.empty.incrementAndGet();
        }
    }

    public void recordOverlap(String sourceProvider, String targetProvider, double overlap) {
        resultOverlap.put(routeKey(sourceProvider, targetProvider),
                Math.max(0d, Math.min(1d, overlap)));
    }

    public Snapshot snapshot() {
        Map<String, OperationSnapshot> operationSnapshot = new LinkedHashMap<>();
        operations.forEach((key, value) -> operationSnapshot.put(key,
                new OperationSnapshot(value.calls.get(), value.failures.get(), value.totalNanos.get())));
        Map<String, Double> emptyRates = new LinkedHashMap<>();
        resultCounters.forEach((key, value) -> emptyRates.put(key,
                value.calls.get() == 0 ? 0d : (double) value.empty.get() / value.calls.get()));
        return new Snapshot(operationSnapshot, copyCounters(fallbacks), copyCounters(dualWriteFailures),
                copyCounters(syncEnqueued), copyCounters(syncSucceeded), copyCounters(syncFailed),
                new LinkedHashMap<>(migrations), emptyRates, new LinkedHashMap<>(resultOverlap));
    }

    private static Map<String, Long> copyCounters(Map<String, AtomicLong> source) {
        Map<String, Long> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, value.get()));
        return copy;
    }

    private static void increment(Map<String, AtomicLong> counters, String key) {
        counters.computeIfAbsent(key, ignored -> new AtomicLong()).incrementAndGet();
    }

    private static String routeKey(String source, String target) {
        return normalize(source) + "->" + normalize(target);
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? "unknown" : value.trim().toLowerCase();
    }

    private static final class OperationCounter {
        private final AtomicLong calls = new AtomicLong();
        private final AtomicLong failures = new AtomicLong();
        private final AtomicLong totalNanos = new AtomicLong();
    }

    private static final class ResultCounter {
        private final AtomicLong calls = new AtomicLong();
        private final AtomicLong empty = new AtomicLong();
    }

    public record OperationSnapshot(long calls, long failures, long totalNanos) {
        public long averageNanos() {
            return calls == 0 ? 0L : totalNanos / calls;
        }
    }

    public record MigrationProgress(long totalCount, long checkpoint, long failedCount, String status) {
        public int progressPercent() {
            if (totalCount <= 0) {
                return "SUCCEEDED".equalsIgnoreCase(status) ? 100 : 0;
            }
            return (int) Math.min(100L, Math.max(0L, checkpoint * 100L / totalCount));
        }
    }

    public record Snapshot(Map<String, OperationSnapshot> operations,
                           Map<String, Long> fallbacks,
                           Map<String, Long> dualWriteFailures,
                           Map<String, Long> syncEnqueued,
                           Map<String, Long> syncSucceeded,
                           Map<String, Long> syncFailed,
                           Map<String, MigrationProgress> migrations,
                           Map<String, Double> resultEmptyRates,
                           Map<String, Double> resultOverlap) {
    }
}
