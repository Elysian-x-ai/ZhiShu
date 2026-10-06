package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import com.yizhaoqi.smartpai.vector.VectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreCapabilities;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import com.yizhaoqi.smartpai.vector.VectorStoreStats;
import com.yizhaoqi.smartpai.vector.MilvusVectorStore;
import com.yizhaoqi.smartpai.config.MilvusStoreManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class VectorStoreRouter implements VectorStore {
    private static final Logger logger = LoggerFactory.getLogger(VectorStoreRouter.class);
    private final VectorStoreConfigService configService;
    private final Map<String, VectorStore> stores = new ConcurrentHashMap<>();
    private final ObjectProvider<VectorStoreSyncTaskService> syncTaskProvider;
    private final VectorStoreMetrics metrics;

    public VectorStoreRouter(VectorStoreConfigService configService, ElasticsearchService elasticsearchService) {
        this(configService, elasticsearchService, null, null, new VectorStoreMetrics());
    }

    public VectorStoreRouter(VectorStoreConfigService configService,
                             ElasticsearchService elasticsearchService,
                             ObjectProvider<MilvusVectorStore> milvusProvider) {
        this(configService, elasticsearchService, milvusProvider, null, new VectorStoreMetrics());
    }

    public VectorStoreRouter(VectorStoreConfigService configService,
                             ElasticsearchService elasticsearchService,
                             ObjectProvider<MilvusVectorStore> milvusProvider,
                             ObjectProvider<VectorStoreSyncTaskService> syncTaskProvider) {
        this(configService, elasticsearchService, milvusProvider, syncTaskProvider, new VectorStoreMetrics());
    }

    public VectorStoreRouter(VectorStoreConfigService configService,
                             ElasticsearchService elasticsearchService,
                             ObjectProvider<MilvusVectorStore> milvusProvider,
                             ObjectProvider<VectorStoreSyncTaskService> syncTaskProvider,
                             VectorStoreMetrics metrics) {
        this(configService, elasticsearchService, milvusProvider, syncTaskProvider, metrics, null);
    }

    @Autowired
    public VectorStoreRouter(VectorStoreConfigService configService,
                             ElasticsearchService elasticsearchService,
                             ObjectProvider<MilvusVectorStore> milvusProvider,
                             ObjectProvider<VectorStoreSyncTaskService> syncTaskProvider,
                             VectorStoreMetrics metrics,
                             ObjectProvider<MilvusStoreManager> milvusManagerProvider) {
        this.configService = configService;
        this.syncTaskProvider = syncTaskProvider;
        this.metrics = metrics == null ? new VectorStoreMetrics() : metrics;
        this.stores.put(VectorStoreConfigService.ES, elasticsearchService);
        if (milvusProvider != null) {
            milvusProvider.ifAvailable(store -> registerStore(VectorStoreConfigService.MILVUS, store));
        }
        MilvusStoreManager manager = milvusManagerProvider == null ? null : milvusManagerProvider.getIfAvailable();
        if (manager != null) {
            manager.setListener(store -> {
                if (store == null) {
                    stores.remove(VectorStoreConfigService.MILVUS);
                } else {
                    registerStore(VectorStoreConfigService.MILVUS, store);
                }
            });
        }
    }

    public VectorStoreRouter(VectorStoreConfigService configService, Map<String, VectorStore> stores) {
        this(configService, stores, null, new VectorStoreMetrics());
    }

    public VectorStoreRouter(VectorStoreConfigService configService, Map<String, VectorStore> stores,
                             VectorStoreSyncTaskService syncTaskService) {
        this(configService, stores, syncTaskService, new VectorStoreMetrics());
    }

    public VectorStoreRouter(VectorStoreConfigService configService, Map<String, VectorStore> stores,
                             VectorStoreSyncTaskService syncTaskService, VectorStoreMetrics metrics) {
        this.configService = configService;
        this.syncTaskProvider = syncTaskService == null ? null : new FixedObjectProvider<>(syncTaskService);
        this.metrics = metrics == null ? new VectorStoreMetrics() : metrics;
        this.stores.putAll(stores);
    }

    public void registerStore(String provider, VectorStore store) {
        if (provider == null || provider.isBlank() || store == null) {
            throw new IllegalArgumentException("provider 和 store 不能为空");
        }
        stores.put(provider.trim().toLowerCase(), store);
    }

    public String currentReadProvider() {
        return configService.getSettings().runtime().readProvider();
    }

    @Override
    public void upsertBatch(List<VectorRecord> records) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        String primaryProvider = runtime.writeProvider();
        VectorStore primary = requiredStore(primaryProvider);
        long started = System.nanoTime();
        try {
            primary.upsertBatch(records);
            recordOperation(primaryProvider, "upsert", started, true);
        } catch (RuntimeException failure) {
            recordOperation(primaryProvider, "upsert", started, false);
            throw failure;
        }
        String secondaryProvider = secondaryProvider(runtime);
        if (secondaryProvider != null) {
            try {
                requiredStore(secondaryProvider).upsertBatch(records);
                recordOperation(secondaryProvider, "upsert", started, true);
            } catch (RuntimeException failure) {
                recordOperation(secondaryProvider, "upsert", started, false);
                metrics.recordDualWriteFailure(primaryProvider, secondaryProvider);
                enqueueUpsert(records, primaryProvider, secondaryProvider, failure);
            }
        }
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchQuery query) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        return searchOnProvider(runtime.readProvider(), query);
    }

    /** Executes a query against a named registered provider for application-level fusion. */
    public List<VectorSearchResult> searchOnProvider(String provider, VectorSearchQuery query) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        VectorStore readStore = requiredStoreOrNull(provider);
        if (readStore == null) {
            VectorStore fallback = requiredStoreOrNull(VectorStoreConfigService.ES);
            if (fallback == null || VectorStoreConfigService.ES.equalsIgnoreCase(provider)) {
                return List.of();
            }
            metrics.recordFallback(provider, VectorStoreConfigService.ES);
            return fallback.search(query);
        }
        long started = System.nanoTime();
        try {
            List<VectorSearchResult> results = readStore.search(query);
            results = results == null ? List.of() : results;
            recordOperation(provider, "search", started, true);
            metrics.recordResult(provider, query.mode().name(), results == null ? 0 : results.size());
            dispatchShadowSearch(provider, query, results, runtime);
            // Milvus is semantic-only. Keyword candidates must come from ES so hybrid
            // search still works after the read provider is switched to Milvus.
            if (results.isEmpty() && VectorStoreConfigService.MILVUS.equalsIgnoreCase(provider)
                    && query.mode() == VectorSearchQuery.SearchMode.KEYWORD) {
                VectorStore fallback = requiredStoreOrNull(VectorStoreConfigService.ES);
                if (fallback == null) {
                    return results;
                }
                metrics.recordFallback(provider, VectorStoreConfigService.ES);
                List<VectorSearchResult> fallbackResults = fallback.search(query);
                metrics.recordResult(VectorStoreConfigService.ES, query.mode().name(),
                        fallbackResults == null ? 0 : fallbackResults.size());
                return fallbackResults;
            }
            return results;
        } catch (RuntimeException exception) {
            recordOperation(provider, "search", started, false);
            VectorStore fallback = requiredStoreOrNull(VectorStoreConfigService.ES);
            if (fallback == null || fallback == readStore) {
                throw exception;
            }
            metrics.recordFallback(provider, VectorStoreConfigService.ES);
            List<VectorSearchResult> fallbackResults = fallback.search(query);
            metrics.recordResult(VectorStoreConfigService.ES, query.mode().name(),
                    fallbackResults == null ? 0 : fallbackResults.size());
            return fallbackResults;
        }
    }

    /**
     * Executes a query against exactly the named adapter without ES fallback.
     * Migration validation uses this boundary so a source result cannot mask a
     * target adapter's ACL or citation failure.
     */
    public List<VectorSearchResult> searchOnProviderStrict(String provider, VectorSearchQuery query) {
        VectorStore store = requiredStore(provider);
        long started = System.nanoTime();
        try {
            List<VectorSearchResult> results = store.search(query);
            results = results == null ? List.of() : results;
            recordOperation(provider, "search-strict", started, true);
            metrics.recordResult(provider, query.mode().name(), results.size());
            return results;
        } catch (RuntimeException failure) {
            recordOperation(provider, "search-strict", started, false);
            throw failure;
        }
    }

    @Override
    public void deleteByFile(String fileMd5) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        String primaryProvider = runtime.writeProvider();
        long started = System.nanoTime();
        try {
            requiredStore(primaryProvider).deleteByFile(fileMd5);
            recordOperation(primaryProvider, "delete", started, true);
        } catch (RuntimeException failure) {
            recordOperation(primaryProvider, "delete", started, false);
            throw failure;
        }
        String secondaryProvider = secondaryProvider(runtime);
        if (secondaryProvider != null) {
            try {
                requiredStore(secondaryProvider).deleteByFile(fileMd5);
                recordOperation(secondaryProvider, "delete", started, true);
            } catch (RuntimeException failure) {
                recordOperation(secondaryProvider, "delete", started, false);
                metrics.recordDualWriteFailure(primaryProvider, secondaryProvider);
                enqueueDelete(fileMd5, null, primaryProvider, secondaryProvider, failure);
            }
        }
    }

    @Override
    public void deleteByFileAndUser(String fileMd5, String userId) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        String primaryProvider = runtime.writeProvider();
        long started = System.nanoTime();
        try {
            requiredStore(primaryProvider).deleteByFileAndUser(fileMd5, userId);
            recordOperation(primaryProvider, "delete", started, true);
        } catch (RuntimeException failure) {
            recordOperation(primaryProvider, "delete", started, false);
            throw failure;
        }
        String secondaryProvider = secondaryProvider(runtime);
        if (secondaryProvider != null) {
            try {
                requiredStore(secondaryProvider).deleteByFileAndUser(fileMd5, userId);
                recordOperation(secondaryProvider, "delete", started, true);
            } catch (RuntimeException failure) {
                recordOperation(secondaryProvider, "delete", started, false);
                metrics.recordDualWriteFailure(primaryProvider, secondaryProvider);
                enqueueDelete(fileMd5, userId, primaryProvider, secondaryProvider, failure);
            }
        }
    }

    /** Executes a retry against one adapter without re-entering dual-write routing. */
    public void upsertOnProvider(String provider, List<VectorRecord> records) {
        requiredStore(provider).upsertBatch(records);
    }

    /** Executes a retry against one adapter without re-entering dual-write routing. */
    public void deleteOnProvider(String provider, String fileMd5, String userId) {
        VectorStore store = requiredStore(provider);
        if (userId == null || userId.isBlank()) {
            store.deleteByFile(fileMd5);
        } else {
            store.deleteByFileAndUser(fileMd5, userId);
        }
    }

    /** Executes a count against one adapter without applying the active read route. */
    public long countOnProvider(String provider, String fileMd5) {
        return requiredStore(provider).countByFile(fileMd5);
    }

    @Override
    public long countByFile(String fileMd5) {
        return requiredStore(configService.getSettings().runtime().readProvider()).countByFile(fileMd5);
    }

    @Override
    public VectorStoreHealth health() {
        VectorStore store = requiredStoreOrNull(configService.getSettings().runtime().readProvider());
        return store == null ? VectorStoreHealth.unavailable("configured vector store is missing") : store.health();
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        VectorStore store = requiredStoreOrNull(configService.getSettings().runtime().readProvider());
        return store == null ? new VectorStoreCapabilities(false, false, false, false) : store.capabilities();
    }

    @Override
    public VectorStoreStats stats() {
        VectorStore store = requiredStore(configService.getSettings().runtime().readProvider());
        return store.stats();
    }

    /** Returns health for every registered adapter, including inactive adapters. */
    public Map<String, VectorStoreHealth> healthByProvider() {
        Map<String, VectorStoreHealth> result = new LinkedHashMap<>();
        stores.forEach((provider, store) -> {
            try {
                result.put(provider, store.health());
            } catch (RuntimeException failure) {
                result.put(provider, VectorStoreHealth.unavailable("health check failed: " + failure.getMessage()));
            }
        });
        configService.getSettings().providers().forEach((provider, configured) -> {
            if (!configured.enabled() || !configured.active()) {
                result.put(provider, VectorStoreHealth.unavailable("vector store adapter is unavailable"));
            } else if (!result.containsKey(provider)) {
                result.put(provider, VectorStoreHealth.unavailable("vector store adapter is missing"));
            }
        });
        return Map.copyOf(result);
    }

    private String secondaryProvider(VectorStoreConfigService.RuntimeState runtime) {
        if (!runtime.dualWrite()) {
            return null;
        }
        String secondary = runtime.writeProvider() != null && runtime.writeProvider().equals(runtime.readProvider())
                ? runtime.shadowProvider() : runtime.readProvider();
        return secondary == null || secondary.isBlank() || secondary.equalsIgnoreCase(runtime.writeProvider())
                ? null : secondary;
    }

    private void enqueueUpsert(List<VectorRecord> records, String source, String target, RuntimeException failure) {
        if (syncTaskProvider == null) {
            logger.error("向量库双写次库失败且补偿服务未注册: source={}, target={}", source, target, failure);
            return;
        }
        String fileMd5 = records == null || records.isEmpty() ? "unknown" : records.get(0).fileMd5();
        syncTaskProvider.ifAvailable(service -> service.enqueueUpsert(fileMd5, records, source, target, failure));
    }

    private void enqueueDelete(String fileMd5, String userId, String source, String target, RuntimeException failure) {
        if (syncTaskProvider == null) {
            logger.error("向量库删除双写次库失败且补偿服务未注册: source={}, target={}, fileMd5={}", source, target, fileMd5, failure);
            return;
        }
        syncTaskProvider.ifAvailable(service -> service.enqueueDelete(fileMd5, userId, source, target, failure));
    }

    private VectorStore requiredStore(String provider) {
        VectorStore store = requiredStoreOrNull(provider);
        if (store == null) {
            throw new IllegalStateException("向量库 adapter 未注册: " + provider);
        }
        return store;
    }

    private VectorStore requiredStoreOrNull(String provider) {
        return provider == null ? null : stores.get(provider.toLowerCase());
    }

    private void recordOperation(String provider, String operation, long started, boolean success) {
        metrics.recordOperation(provider, operation,
                Duration.ofNanos(Math.max(0L, System.nanoTime() - started)), success);
    }

    private void dispatchShadowSearch(String provider, VectorSearchQuery query,
                                      List<VectorSearchResult> primaryResults,
                                      VectorStoreConfigService.RuntimeState runtime) {
        if (runtime == null || !provider.equalsIgnoreCase(runtime.readProvider())
                || runtime.shadowProvider() == null || runtime.shadowProvider().isBlank()
                || provider.equalsIgnoreCase(runtime.shadowProvider())) {
            return;
        }
        VectorStore shadow = requiredStoreOrNull(runtime.shadowProvider());
        if (shadow == null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            long started = System.nanoTime();
            try {
                List<VectorSearchResult> shadowResults = shadow.search(query);
                recordOperation(runtime.shadowProvider(), "shadow-search", started, true);
                metrics.recordResult(runtime.shadowProvider(), query.mode().name(),
                        shadowResults == null ? 0 : shadowResults.size());
                metrics.recordOverlap(provider, runtime.shadowProvider(), overlap(primaryResults, shadowResults));
            } catch (RuntimeException failure) {
                recordOperation(runtime.shadowProvider(), "shadow-search", started, false);
                logger.warn("Vector-store shadow search failed: provider={}, errorType={}",
                        runtime.shadowProvider(), failure.getClass().getSimpleName());
            }
        });
    }

    private double overlap(List<VectorSearchResult> primary, List<VectorSearchResult> shadow) {
        if (primary == null || primary.isEmpty() || shadow == null || shadow.isEmpty()) {
            return 0d;
        }
        java.util.Set<String> primaryIds = primary.stream().map(VectorSearchResult::id)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> shadowIds = shadow.stream().map(VectorSearchResult::id)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (primaryIds.isEmpty()) {
            return 0d;
        }
        primaryIds.retainAll(shadowIds);
        return (double) primaryIds.size() / primary.size();
    }

    private static final class FixedObjectProvider<T> implements ObjectProvider<T> {
        private final T object;

        private FixedObjectProvider(T object) {
            this.object = object;
        }

        @Override public T getObject(Object... args) { return object; }
        @Override public T getIfAvailable() { return object; }
        @Override public T getIfUnique() { return object; }
        @Override public T getIfAvailable(java.util.function.Supplier<T> supplier) { return object; }
        @Override public T getIfUnique(java.util.function.Supplier<T> supplier) { return object; }
        @Override public java.util.Iterator<T> iterator() { return java.util.List.of(object).iterator(); }
        @Override public java.util.stream.Stream<T> stream() { return java.util.stream.Stream.of(object); }
        @Override public java.util.stream.Stream<T> orderedStream() { return stream(); }
    }
}
