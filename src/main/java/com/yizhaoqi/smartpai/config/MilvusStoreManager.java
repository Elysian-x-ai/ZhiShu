package com.yizhaoqi.smartpai.config;

import com.yizhaoqi.smartpai.client.EmbeddingClient;
import com.yizhaoqi.smartpai.vector.MilvusOperations;
import com.yizhaoqi.smartpai.vector.MilvusVectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Owns the optional Milvus client lifecycle. The client is created lazily when
 * Milvus is enabled at startup or when an administrator enables a persisted
 * provider configuration, so ES-only deployments never open a Milvus socket.
 */
@Component
public class MilvusStoreManager {
    private static final Logger logger = LoggerFactory.getLogger(MilvusStoreManager.class);
    private final boolean startupEnabled;
    private final String startupEndpoint;
    private final String startupToken;
    private final String startupDatabase;
    private final int startupDimension;
    private final String startupMetricType;
    private final String startupModelVersion;
    private final Supplier<String> embeddingModelVersion;
    private volatile MilvusClientV2 client;
    private volatile MilvusVectorStore store;
    private volatile Consumer<MilvusVectorStore> listener;

    @Autowired
    public MilvusStoreManager(
            @Value("${milvus.enabled:false}") boolean startupEnabled,
            @Value("${milvus.endpoint:http://localhost:19530}") String startupEndpoint,
            @Value("${milvus.token:}") String startupToken,
            @Value("${milvus.database:default}") String startupDatabase,
            @Value("${milvus.dimension:2048}") int startupDimension,
            @Value("${milvus.metric-type:COSINE}") String startupMetricType,
            @Value("${milvus.model-version:default}") String startupModelVersion,
            EmbeddingClient embeddingClient) {
        this(startupEnabled, startupEndpoint, startupToken, startupDatabase, startupDimension,
                startupMetricType, startupModelVersion, embeddingClient::currentModelVersion);
    }

    MilvusStoreManager(boolean startupEnabled, String startupEndpoint, String startupToken,
                       String startupDatabase, int startupDimension, String startupMetricType,
                       String startupModelVersion, Supplier<String> embeddingModelVersion) {
        this.startupEnabled = startupEnabled;
        this.startupEndpoint = startupEndpoint;
        this.startupToken = startupToken;
        this.startupDatabase = startupDatabase;
        this.startupDimension = startupDimension;
        this.startupMetricType = startupMetricType;
        this.startupModelVersion = startupModelVersion;
        this.embeddingModelVersion = Objects.requireNonNull(embeddingModelVersion, "embeddingModelVersion");
    }

    @PostConstruct
    public void initialize() {
        if (startupEnabled) {
            try {
                refresh(new ConnectionSettings(true, startupEndpoint, startupToken, startupDatabase,
                        startupDimension, startupMetricType, startupModelVersion));
            } catch (RuntimeException failure) {
                // Milvus is optional: an unavailable server must leave ES-only
                // startup usable. The next admin refresh can retry the connection.
                logger.warn("Milvus startup connection unavailable; keeping adapter disabled: {}",
                        failure.getMessage());
                disable();
            }
        }
    }

    public synchronized void refresh(ConnectionSettings settings) {
        Objects.requireNonNull(settings, "settings");
        if (!settings.enabled()) {
            disable();
            return;
        }
        validate(settings);
        String modelVersion = resolveModelVersion(settings.modelVersion());
        ConnectConfig.ConnectConfigBuilder builder = ConnectConfig.builder()
                .uri(settings.endpoint().trim())
                .dbName(normalizeDatabase(settings.database()))
                .connectTimeoutMs(1_000L)
                .rpcDeadlineMs(1_000L);
        if (settings.token() != null && !settings.token().isBlank()) {
            builder.token(settings.token().trim());
        }
        MilvusClientV2 nextClient = new MilvusClientV2(builder.build());
        MilvusOperations nextOperations = new MilvusConfig.SdkMilvusOperations(nextClient, settings.metricType());
        MilvusVectorStore nextStore = new MilvusVectorStore(nextOperations, settings.dimension(),
                settings.metricType(), modelVersion);
        if (nextStore.health().status() != VectorStoreHealth.Status.HEALTHY) {
            closeQuietly(nextClient);
            throw new IllegalStateException("Milvus connection health check failed");
        }
        MilvusClientV2 previousClient = client;
        client = nextClient;
        store = nextStore;
        notifyListener(nextStore);
        closeQuietly(previousClient);
    }

    public synchronized void disable() {
        MilvusClientV2 previousClient = client;
        client = null;
        store = null;
        notifyListener(null);
        closeQuietly(previousClient);
    }

    public MilvusVectorStore getStore() {
        return store;
    }

    public boolean isAvailable() {
        return store != null;
    }

    /**
     * Returns whether the current adapter can reach Milvus. A constructed SDK
     * client is not sufficient because the SDK may defer socket establishment
     * until the first operation.
     */
    public boolean isReady() {
        MilvusVectorStore current = store;
        if (current == null) {
            return false;
        }
        try {
            return current.health().status() == VectorStoreHealth.Status.HEALTHY;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    /** Probes a candidate connection without replacing the active adapter. */
    public boolean testConnection(ConnectionSettings settings) {
        Objects.requireNonNull(settings, "settings");
        if (!settings.enabled()) {
            return false;
        }
        validate(settings);
        String modelVersion = resolveModelVersion(settings.modelVersion());
        ConnectConfig.ConnectConfigBuilder builder = ConnectConfig.builder()
                .uri(settings.endpoint().trim())
                .dbName(normalizeDatabase(settings.database()))
                .connectTimeoutMs(1_000L)
                .rpcDeadlineMs(1_000L);
        if (settings.token() != null && !settings.token().isBlank()) {
            builder.token(settings.token().trim());
        }
        MilvusClientV2 probe = new MilvusClientV2(builder.build());
        try {
            MilvusVectorStore probeStore = new MilvusVectorStore(
                    new MilvusConfig.SdkMilvusOperations(probe, settings.metricType()),
                    settings.dimension(), settings.metricType(), modelVersion);
            return probeStore.health().status() == VectorStoreHealth.Status.HEALTHY;
        } finally {
            closeQuietly(probe);
        }
    }

    public synchronized void setListener(Consumer<MilvusVectorStore> listener) {
        this.listener = listener;
        notifyListener(store);
    }

    @PreDestroy
    public synchronized void close() {
        closeQuietly(client);
        client = null;
        store = null;
    }

    private String resolveModelVersion(String configured) {
        if (configured == null || configured.isBlank() || "default".equalsIgnoreCase(configured.trim())) {
            String current = embeddingModelVersion.get();
            if (current == null || current.isBlank()) {
                throw new IllegalStateException("无法确定 Milvus active model version");
            }
            return current.trim();
        }
        return configured.trim();
    }

    private void validate(ConnectionSettings settings) {
        String endpoint = settings.endpoint() == null ? "" : settings.endpoint().trim().toLowerCase(Locale.ROOT);
        if (!(endpoint.startsWith("http://") || endpoint.startsWith("https://") || endpoint.startsWith("tcp://"))) {
            throw new IllegalArgumentException("Milvus endpoint 必须使用 http(s):// 或 tcp:// 协议");
        }
        if (settings.dimension() <= 0) {
            throw new IllegalArgumentException("Milvus dimension 必须大于 0");
        }
    }

    private String normalizeDatabase(String database) {
        return database == null || database.isBlank() ? "default" : database.trim();
    }

    private void notifyListener(MilvusVectorStore current) {
        Consumer<MilvusVectorStore> currentListener = listener;
        if (currentListener != null) {
            currentListener.accept(current);
        }
    }

    private void closeQuietly(MilvusClientV2 value) {
        if (value == null) {
            return;
        }
        try {
            value.close();
        } catch (RuntimeException ignored) {
            // Shutdown and replacement must not mask the new adapter state.
        }
    }

    public record ConnectionSettings(boolean enabled, String endpoint, String token, String database,
                                     int dimension, String metricType, String modelVersion) {
    }
}
