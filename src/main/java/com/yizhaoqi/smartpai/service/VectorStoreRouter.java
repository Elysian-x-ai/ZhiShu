package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import com.yizhaoqi.smartpai.vector.VectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreCapabilities;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import com.yizhaoqi.smartpai.vector.VectorStoreStats;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class VectorStoreRouter implements VectorStore {
    private final VectorStoreConfigService configService;
    private final Map<String, VectorStore> stores = new ConcurrentHashMap<>();

    @Autowired
    public VectorStoreRouter(VectorStoreConfigService configService, ElasticsearchService elasticsearchService) {
        this.configService = configService;
        this.stores.put(VectorStoreConfigService.ES, elasticsearchService);
    }

    public VectorStoreRouter(VectorStoreConfigService configService, Map<String, VectorStore> stores) {
        this.configService = configService;
        this.stores.putAll(stores);
    }

    public void registerStore(String provider, VectorStore store) {
        if (provider == null || provider.isBlank() || store == null) {
            throw new IllegalArgumentException("provider 和 store 不能为空");
        }
        stores.put(provider.trim().toLowerCase(), store);
    }

    @Override
    public void upsertBatch(List<VectorRecord> records) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        VectorStore primary = requiredStore(runtime.writeProvider());
        primary.upsertBatch(records);
        if (runtime.dualWrite()) {
            String secondaryProvider = runtime.readProvider().equals(runtime.writeProvider())
                    ? runtime.shadowProvider() : runtime.readProvider();
            if (secondaryProvider != null && !secondaryProvider.isBlank()) {
                requiredStore(secondaryProvider).upsertBatch(records);
            }
        }
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchQuery query) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        VectorStore readStore = requiredStoreOrNull(runtime.readProvider());
        if (readStore == null) {
            return List.of();
        }
        try {
            return readStore.search(query);
        } catch (RuntimeException exception) {
            VectorStore fallback = requiredStoreOrNull(VectorStoreConfigService.ES);
            if (fallback == null || fallback == readStore) {
                throw exception;
            }
            return fallback.search(query);
        }
    }

    @Override
    public void deleteByFile(String fileMd5) {
        deleteOnConfiguredStores(store -> store.deleteByFile(fileMd5));
    }

    @Override
    public void deleteByFileAndUser(String fileMd5, String userId) {
        deleteOnConfiguredStores(store -> store.deleteByFileAndUser(fileMd5, userId));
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

    private void deleteOnConfiguredStores(java.util.function.Consumer<VectorStore> operation) {
        VectorStoreConfigService.RuntimeState runtime = configService.getSettings().runtime();
        List<String> providers = new ArrayList<>();
        providers.add(runtime.writeProvider());
        if (runtime.dualWrite() && runtime.readProvider() != null) {
            providers.add(runtime.readProvider());
        }
        providers.stream().filter(java.util.Objects::nonNull).distinct()
                .map(this::requiredStore).forEach(operation);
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
}
