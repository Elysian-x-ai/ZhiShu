package com.yizhaoqi.smartpai.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/** Persisted retry record for a failed secondary vector-store operation. */
@Data
@Entity
@Table(name = "vector_store_sync_tasks", indexes = {
        @Index(name = "idx_vector_sync_due", columnList = "status,next_retry_at"),
        @Index(name = "idx_vector_sync_target", columnList = "target_provider,status")
})
public class VectorStoreSyncTask {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 512)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_type", nullable = false, length = 16)
    private OperationType operationType;

    @Column(name = "file_md5", nullable = false, length = 128)
    private String fileMd5;

    @Column(name = "user_id", length = 128)
    private String userId;

    @Column(name = "chunk_ids_json", columnDefinition = "TEXT")
    private String chunkIdsJson;

    @Column(name = "records_json", columnDefinition = "LONGTEXT")
    private String recordsJson;

    @Column(name = "source_provider", nullable = false, length = 64)
    private String sourceProvider;

    @Column(name = "target_provider", nullable = false, length = 64)
    private String targetProvider;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "max_retries", nullable = false)
    private int maxRetries = 10;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.PENDING;

    @Column(name = "last_error", length = 2000)
    private String lastError;

    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    public enum OperationType {
        UPSERT, DELETE
    }

    public enum Status {
        PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED
    }
}
