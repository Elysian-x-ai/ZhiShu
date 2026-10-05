package com.yizhaoqi.smartpai.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "vector_store_configs", indexes = {
        @Index(name = "idx_vector_store_provider", columnList = "provider_code", unique = true)
})
public class VectorStoreConfig {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "provider_code", nullable = false, length = 64)
    private String providerCode;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "endpoint", nullable = false, length = 512)
    private String endpoint;

    @Column(name = "database_name", length = 128)
    private String databaseName;

    @Column(name = "collection_name", length = 255)
    private String collectionName;

    @Column(name = "embedding_dimension")
    private Integer dimension;

    @Column(name = "metric_type", length = 32)
    private String metricType;

    @Column(name = "model_version", length = 255)
    private String modelVersion;

    @Column(name = "credential_ciphertext", length = 2048)
    private String credentialCiphertext;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(nullable = false)
    private boolean active = false;

    @Column(name = "read_provider", length = 64)
    private String readProvider;

    @Column(name = "write_provider", length = 64)
    private String writeProvider;

    @Column(name = "dual_write", nullable = false)
    private boolean dualWrite = false;

    @Column(name = "shadow_provider", length = 64)
    private String shadowProvider;

    @Column(name = "migration_status", length = 32)
    private String migrationStatus;

    @Column(name = "updated_by", nullable = false, length = 255)
    private String updatedBy;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
