package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreConfig;
import com.yizhaoqi.smartpai.repository.VectorStoreConfigRepository;
import com.yizhaoqi.smartpai.config.MilvusStoreManager;
import com.yizhaoqi.smartpai.utils.SecretCryptoService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class VectorStoreConfigService {
    private static final Logger logger = LoggerFactory.getLogger(VectorStoreConfigService.class);
    public static final String ES = "es";
    public static final String MILVUS = "milvus";
    private static final int DEFAULT_DIMENSION = 2048;

    private final VectorStoreConfigRepository repository;
    private final SecretCryptoService secretCryptoService;
    private final ObjectProvider<MilvusStoreManager> milvusManagerProvider;
    private final ObjectProvider<VectorStoreRouter> routerProvider;
    private volatile SettingsView currentSettings = SettingsView.defaults();

    public VectorStoreConfigService(VectorStoreConfigRepository repository, SecretCryptoService secretCryptoService) {
        this(repository, secretCryptoService, null, null);
    }

    public VectorStoreConfigService(VectorStoreConfigRepository repository,
                                    SecretCryptoService secretCryptoService,
                                    ObjectProvider<MilvusStoreManager> milvusManagerProvider) {
        this(repository, secretCryptoService, milvusManagerProvider, null);
    }

    @Autowired
    public VectorStoreConfigService(VectorStoreConfigRepository repository,
                                    SecretCryptoService secretCryptoService,
                                    ObjectProvider<MilvusStoreManager> milvusManagerProvider,
                                    ObjectProvider<VectorStoreRouter> routerProvider) {
        this.repository = repository;
        this.secretCryptoService = secretCryptoService;
        this.milvusManagerProvider = milvusManagerProvider;
        this.routerProvider = routerProvider;
    }

    @PostConstruct
    public void loadPersistedConfigs() {
        reloadSettings();
    }

    public SettingsView getSettings() {
        return currentSettings;
    }

    public synchronized void reloadSettings() {
        Map<String, ProviderView> providers = new LinkedHashMap<>(SettingsView.defaults().providers());
        RuntimeState runtime = SettingsView.defaults().runtime();
        List<VectorStoreConfig> persisted = repository.findAll();
        for (VectorStoreConfig entity : persisted) {
            ProviderView fallback = providers.get(entity.getProviderCode());
            if (fallback == null) {
                fallback = new ProviderView(entity.getProviderCode(), entity.getDisplayName(), entity.getEndpoint(),
                        entity.getDatabaseName(), entity.getCollectionName(), entity.getDimension(),
                        entity.getMetricType(), entity.isEnabled(), entity.isActive(), "");
            }
            String credential = secretCryptoService.decrypt(entity.getCredentialCiphertext());
            providers.put(entity.getProviderCode(), new ProviderView(
                    entity.getProviderCode(), entity.getDisplayName(), entity.getEndpoint(), entity.getDatabaseName(),
                    entity.getCollectionName(), entity.getDimension() == null ? fallback.dimension() : entity.getDimension(),
                    entity.getMetricType() == null ? fallback.metricType() : entity.getMetricType(), entity.isEnabled(),
                    entity.isActive(), secretCryptoService.mask(credential),
                    entity.getModelVersion() == null ? fallback.modelVersion() : entity.getModelVersion()));
            if (entity.getReadProvider() != null && !entity.getReadProvider().isBlank()) {
                runtime = new RuntimeState(entity.getReadProvider(),
                        entity.getWriteProvider() == null ? runtime.writeProvider() : entity.getWriteProvider(),
                        entity.isDualWrite(), entity.getShadowProvider(),
                        entity.getMigrationStatus() == null ? runtime.migrationStatus() : entity.getMigrationStatus());
            }
        }
        currentSettings = new SettingsView(Map.copyOf(providers), runtime);
        refreshMilvusAdapter();
    }

    public synchronized SettingsView updateSettings(UpdateVectorStoreRequest request, String updatedBy) {
        if (request == null || request.providers() == null || request.providers().isEmpty()) {
            throw new IllegalArgumentException("向量库配置不能为空");
        }
        Map<String, ProviderView> providers = new LinkedHashMap<>(currentSettings.providers());
        for (ProviderUpsertRequest item : request.providers()) {
            String provider = normalizeProvider(item.provider());
            if (!ES.equals(provider) && !MILVUS.equals(provider)) {
                throw new IllegalArgumentException("不支持的向量库 provider: " + provider);
            }
            int dimension = item.dimension() == null ? DEFAULT_DIMENSION : item.dimension();
            if (dimension <= 0) {
                throw new IllegalArgumentException("向量维度必须大于 0");
            }
            if (MILVUS.equals(provider) && dimension != DEFAULT_DIMENSION
                    && (item.modelVersion() == null || item.modelVersion().isBlank())) {
                throw new IllegalArgumentException("Milvus 维度必须与当前 Embedding 模型一致: " + DEFAULT_DIMENSION);
            }
            ProviderView fallback = providers.get(provider);
            ProviderView view = new ProviderView(provider,
                    fallback == null ? provider : fallback.displayName(),
                    requireText(item.endpoint(), provider + " endpoint"), item.databaseName(), item.collectionName(),
                    dimension, item.metricType() == null ? "COSINE" : item.metricType(),
                    item.enabled() == null || item.enabled(), fallback != null && fallback.active(),
                    fallback == null ? "" : fallback.credentialMasked(),
                    item.modelVersion() == null || item.modelVersion().isBlank()
                            ? (fallback == null ? null : fallback.modelVersion()) : item.modelVersion().trim());
            RuntimeState runtime = currentSettings.runtime();
            if (Boolean.FALSE.equals(item.enabled())
                    && (provider.equals(runtime.readProvider()) || provider.equals(runtime.writeProvider())
                    || provider.equals(runtime.shadowProvider()))) {
                throw new IllegalArgumentException("不能禁用当前运行路由使用的向量库: " + provider);
            }
            providers.put(provider, view);
            VectorStoreConfig entity = repository.findByProviderCode(provider).orElseGet(VectorStoreConfig::new);
            entity.setProviderCode(provider);
            entity.setDisplayName(view.displayName());
            entity.setEndpoint(view.endpoint());
            entity.setDatabaseName(view.databaseName());
            entity.setCollectionName(view.collectionName());
            entity.setDimension(view.dimension());
            entity.setMetricType(view.metricType());
            entity.setModelVersion(view.modelVersion());
            entity.setEnabled(view.enabled());
            entity.setActive(view.active());
            entity.setUpdatedBy(updatedBy);
            if (item.apiKey() != null && !item.apiKey().isBlank()) {
                entity.setCredentialCiphertext(secretCryptoService.encrypt(item.apiKey()));
            }
            repository.save(entity);
        }
        currentSettings = new SettingsView(Map.copyOf(providers), currentSettings.runtime());
        refreshMilvusAdapter();
        return currentSettings;
    }

    public synchronized SettingsView updateRuntime(RuntimeUpdateRequest request, String updatedBy) {
        if (request == null) {
            throw new IllegalArgumentException("向量库运行状态不能为空");
        }
        String read = normalizeProvider(request.readProvider());
        String write = normalizeProvider(request.writeProvider());
        validateEnabled(read);
        validateEnabled(write);
        validateReady(read);
        validateReady(write);
        if (!ES.equals(read) && !"SUCCEEDED".equalsIgnoreCase(currentSettings.runtime().migrationStatus())) {
            throw new IllegalArgumentException("切换到专业向量库前必须完成迁移");
        }
        if ("SUCCEEDED".equalsIgnoreCase(request.migrationStatus())
                && !"SUCCEEDED".equalsIgnoreCase(currentSettings.runtime().migrationStatus())) {
            throw new IllegalArgumentException("迁移状态必须由迁移任务完成后写入");
        }
        String shadow = normalizeNullableProvider(request.shadowProvider());
        if (request.dualWrite() && read.equals(write)) {
            if (shadow == null || shadow.equals(read)) {
                throw new IllegalArgumentException("读写同库双写时必须指定不同的影子向量库");
            }
            validateEnabled(shadow);
            validateReady(shadow);
        } else if (shadow != null) {
            validateEnabled(shadow);
            validateReady(shadow);
        }
        String migrationStatus = request.migrationStatus() == null || request.migrationStatus().isBlank()
                ? currentSettings.runtime().migrationStatus() : request.migrationStatus();
        RuntimeState runtime = new RuntimeState(read, write, request.dualWrite(), shadow, migrationStatus);
        SettingsView nextSettings = currentSettings.withRuntime(runtime);
        VectorStoreConfig entity = repository.findByProviderCode(ES).orElseGet(VectorStoreConfig::new);
        entity.setProviderCode(ES);
        entity.setDisplayName(nextSettings.providers().get(ES).displayName());
        entity.setEndpoint(nextSettings.providers().get(ES).endpoint());
        entity.setDimension(nextSettings.providers().get(ES).dimension());
        entity.setModelVersion(nextSettings.providers().get(ES).modelVersion());
        entity.setEnabled(nextSettings.providers().get(ES).enabled());
        entity.setReadProvider(runtime.readProvider());
        entity.setWriteProvider(runtime.writeProvider());
        entity.setDualWrite(runtime.dualWrite());
        entity.setShadowProvider(runtime.shadowProvider());
        entity.setMigrationStatus(runtime.migrationStatus());
        entity.setUpdatedBy(updatedBy);
        repository.save(entity);
        currentSettings = nextSettings;
        return currentSettings;
    }

    public synchronized SettingsView markMigrationSucceeded(String updatedBy) {
        RuntimeState runtime = currentSettings.runtime();
        SettingsView nextSettings = currentSettings.withRuntime(new RuntimeState(runtime.readProvider(), runtime.writeProvider(),
                runtime.dualWrite(), runtime.shadowProvider(), "SUCCEEDED"));
        VectorStoreConfig entity = repository.findByProviderCode(ES).orElseGet(VectorStoreConfig::new);
        ProviderView es = nextSettings.providers().get(ES);
        entity.setProviderCode(ES);
        entity.setDisplayName(es.displayName());
        entity.setEndpoint(es.endpoint());
        entity.setDimension(es.dimension());
        entity.setModelVersion(es.modelVersion());
        entity.setEnabled(es.enabled());
        entity.setReadProvider(runtime.readProvider());
        entity.setWriteProvider(runtime.writeProvider());
        entity.setDualWrite(runtime.dualWrite());
        entity.setShadowProvider(runtime.shadowProvider());
        entity.setMigrationStatus("SUCCEEDED");
        entity.setUpdatedBy(updatedBy == null || updatedBy.isBlank() ? "system" : updatedBy);
        repository.save(entity);
        currentSettings = nextSettings;
        return currentSettings;
    }

    public ConnectivityTestView testConnection(String provider, ConnectionTestRequest request) {
        String normalized = normalizeProvider(provider);
        if (request == null || request.endpoint() == null || request.endpoint().isBlank()) {
            throw new IllegalArgumentException("连接测试 endpoint 不能为空");
        }
        ProviderView view = currentSettings.providers().get(normalized);
        if (view == null) {
            throw new IllegalArgumentException("不支持的向量库 provider: " + normalized);
        }
        if (MILVUS.equals(normalized)) {
            MilvusStoreManager manager = milvusManagerProvider == null ? null : milvusManagerProvider.getIfAvailable();
            if (manager == null || !manager.testConnection(new MilvusStoreManager.ConnectionSettings(
                    true, request.endpoint(), request.credential(), view.databaseName(), view.dimension(),
                    view.metricType(), view.modelVersion()))) {
                throw new IllegalArgumentException("Milvus 连接健康检查失败");
            }
        } else {
            VectorStoreRouter router = routerProvider == null ? null : routerProvider.getIfAvailable();
            if (router == null || router.healthByProvider().getOrDefault(ES,
                    com.yizhaoqi.smartpai.vector.VectorStoreHealth.unavailable("missing")).status()
                    != com.yizhaoqi.smartpai.vector.VectorStoreHealth.Status.HEALTHY) {
                throw new IllegalArgumentException("Elasticsearch 连接健康检查失败");
            }
        }
        return new ConnectivityTestView(true, normalized + " 连接健康检查通过");
    }

    private void refreshMilvusAdapter() {
        if (milvusManagerProvider == null) {
            return;
        }
        MilvusStoreManager manager = milvusManagerProvider.getIfAvailable();
        if (manager == null) {
            return;
        }
        ProviderView view = currentSettings.providers().get(MILVUS);
        java.util.Optional<VectorStoreConfig> persisted = repository.findByProviderCode(MILVUS);
        // Preserve an explicitly enabled startup adapter until an administrator
        // creates a persisted Milvus row and chooses to disable it.
        if (view == null || (!view.enabled() && persisted.isEmpty())) {
            return;
        }
        if (!view.enabled()) {
            manager.disable();
            setMilvusActive(false);
            persistMilvusActive(false);
            return;
        }
        String token = persisted
                .map(VectorStoreConfig::getCredentialCiphertext)
                .map(secretCryptoService::decrypt)
                .orElse("");
        boolean hadAdapter = manager.isAvailable();
        try {
            manager.refresh(new MilvusStoreManager.ConnectionSettings(true, view.endpoint(), token,
                    view.databaseName(), view.dimension(), view.metricType(), view.modelVersion()));
            // MilvusStoreManager validates the new client before swapping it in;
            // avoid a second health probe here that could discard a valid adapter
            // during a transient network blip.
            setMilvusActive(true);
            persistMilvusActive(true);
        } catch (RuntimeException failure) {
            // Configuration is durable and can be retried later, while an
            // unavailable optional backend must not break the ES-only path.
            logger.warn("Milvus adapter refresh failed; keeping configuration disabled at runtime: {}",
                    failure.getMessage());
            if (!hadAdapter) {
                try {
                    manager.disable();
                } catch (RuntimeException disableFailure) {
                    logger.warn("Milvus adapter disable after refresh failure also failed: {}",
                            disableFailure.getMessage());
                }
            }
            setMilvusActive(false);
            persistMilvusActive(false);
        }
    }

    private void validateEnabled(String provider) {
        ProviderView view = currentSettings.providers().get(provider);
        if (view == null || !view.enabled()) {
            throw new IllegalArgumentException("向量库未启用: " + provider);
        }
    }

    private void validateReady(String provider) {
        if (!MILVUS.equals(provider)) {
            return;
        }
        ProviderView view = currentSettings.providers().get(MILVUS);
        if (view == null || !view.active()) {
            throw new IllegalArgumentException("向量库 adapter 尚未就绪: " + provider);
        }
        MilvusStoreManager manager = milvusManagerProvider == null ? null : milvusManagerProvider.getIfAvailable();
        if (manager == null || !manager.isReady()) {
            throw new IllegalArgumentException("向量库 adapter 尚未就绪: " + provider);
        }
    }

    private void setMilvusActive(boolean active) {
        ProviderView current = currentSettings.providers().get(MILVUS);
        if (current == null || current.active() == active) {
            return;
        }
        Map<String, ProviderView> providers = new LinkedHashMap<>(currentSettings.providers());
        providers.put(MILVUS, new ProviderView(current.provider(), current.displayName(), current.endpoint(),
                current.databaseName(), current.collectionName(), current.dimension(), current.metricType(),
                current.enabled(), active, current.credentialMasked(), current.modelVersion()));
        currentSettings = new SettingsView(Map.copyOf(providers), currentSettings.runtime());
    }

    private void persistMilvusActive(boolean active) {
        try {
            repository.findByProviderCode(MILVUS).ifPresent(entity -> {
                if (entity.isActive() == active) {
                    return;
                }
                entity.setActive(active);
                if (entity.getUpdatedBy() == null || entity.getUpdatedBy().isBlank()) {
                    entity.setUpdatedBy("system");
                }
                repository.save(entity);
            });
        } catch (RuntimeException failure) {
            // Health status is useful across restarts, but a persistence failure
            // must not take down an otherwise usable vector-store adapter.
            logger.warn("Failed to persist Milvus adapter status: {}", failure.getMessage());
        }
    }

    private String normalizeProvider(String provider) {
        if (provider == null || provider.isBlank()) {
            throw new IllegalArgumentException("provider 不能为空");
        }
        return provider.trim().toLowerCase();
    }

    private String normalizeNullableProvider(String provider) {
        return provider == null || provider.isBlank() ? null : normalizeProvider(provider);
    }

    private String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value.trim();
    }

    public record ProviderUpsertRequest(String provider, String endpoint, String databaseName,
                                        String collectionName, Integer dimension, String metricType,
                                        String apiKey, Boolean enabled, String modelVersion) {
        public ProviderUpsertRequest(String provider, String endpoint, String databaseName,
                                     String collectionName, Integer dimension, String metricType,
                                     String apiKey, Boolean enabled) {
            this(provider, endpoint, databaseName, collectionName, dimension, metricType, apiKey, enabled, null);
        }
    }

    public record UpdateVectorStoreRequest(List<ProviderUpsertRequest> providers) {
    }

    public record RuntimeUpdateRequest(String readProvider, String writeProvider, boolean dualWrite,
                                       String shadowProvider, String migrationStatus) {
    }

    public record ConnectionTestRequest(String endpoint, String credential) {
    }

    public record ConnectivityTestView(boolean success, String message) {
    }

    public record ProviderView(String provider, String displayName, String endpoint, String databaseName,
                               String collectionName, Integer dimension, String metricType, boolean enabled,
                               boolean active, String credentialMasked, String modelVersion) {
        public ProviderView(String provider, String displayName, String endpoint, String databaseName,
                            String collectionName, Integer dimension, String metricType, boolean enabled,
                            boolean active, String credentialMasked) {
            this(provider, displayName, endpoint, databaseName, collectionName, dimension, metricType,
                    enabled, active, credentialMasked, null);
        }
    }

    public record RuntimeState(String readProvider, String writeProvider, boolean dualWrite,
                               String shadowProvider, String migrationStatus) {
    }

    public record SettingsView(Map<String, ProviderView> providers, RuntimeState runtime) {
        public static SettingsView defaults() {
            ProviderView es = new ProviderView(ES, "Elasticsearch", "http://localhost:9200", null,
                    "knowledge_base", DEFAULT_DIMENSION, "COSINE", true, true, "", "aliyun:text-embedding-v4:2048");
            ProviderView milvus = new ProviderView(MILVUS, "Milvus", "http://localhost:19530", "default",
                    "knowledge_base__text_embedding_v4__2048", DEFAULT_DIMENSION, "COSINE", false, false, "",
                    "aliyun:text-embedding-v4:2048");
            return new SettingsView(Map.of(ES, es, MILVUS, milvus),
                    new RuntimeState(ES, ES, false, null, "IDLE"));
        }

        public SettingsView withRuntime(RuntimeState runtimeState) {
            return new SettingsView(providers, runtimeState);
        }
    }
}
