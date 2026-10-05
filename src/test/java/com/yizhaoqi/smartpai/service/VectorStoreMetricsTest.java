package com.yizhaoqi.smartpai.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VectorStoreMetricsTest {
    @Test
    void recordsOperationsFallbacksDualWriteFailuresAndMigrationProgress() {
        VectorStoreMetrics metrics = new VectorStoreMetrics();

        metrics.recordOperation("milvus", "search", Duration.ofMillis(3), true);
        metrics.recordOperation("milvus", "search", Duration.ofMillis(2), false);
        metrics.recordFallback("milvus", "es");
        metrics.recordDualWriteFailure("es", "milvus");
        metrics.recordSyncEnqueued("milvus");
        metrics.recordSyncSucceeded("milvus");
        metrics.recordMigrationStarted("es", "milvus", 10);
        metrics.recordMigrationProgress("es", "milvus", 10, 4, 0, "RUNNING");
        metrics.recordResult("milvus", "semantic", 0);
        metrics.recordResult("milvus", "semantic", 2);
        metrics.recordOverlap("es", "milvus", 0.75d);

        VectorStoreMetrics.Snapshot snapshot = metrics.snapshot();

        assertEquals(2, snapshot.operations().get("milvus:search").calls());
        assertEquals(1, snapshot.operations().get("milvus:search").failures());
        assertEquals(1, snapshot.fallbacks().get("milvus->es"));
        assertEquals(1, snapshot.dualWriteFailures().get("es->milvus"));
        assertEquals(1, snapshot.syncEnqueued().get("milvus"));
        assertEquals(1, snapshot.syncSucceeded().get("milvus"));
        assertEquals(4, snapshot.migrations().get("es->milvus").checkpoint());
        assertEquals(40, snapshot.migrations().get("es->milvus").progressPercent());
        assertEquals(0.5d, snapshot.resultEmptyRates().get("milvus:semantic"), 0.0001d);
        assertEquals(0.75d, snapshot.resultOverlap().get("es->milvus"), 0.0001d);
    }
}
