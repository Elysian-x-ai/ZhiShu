package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import com.yizhaoqi.smartpai.vector.VectorStore;
import com.yizhaoqi.smartpai.vector.VectorStoreCapabilities;
import com.yizhaoqi.smartpai.vector.VectorStoreHealth;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class VectorStoreRouterTest {
    @Test
    void routesSearchToConfiguredReadProvider() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStore milvus = mock(VectorStore.class);
        VectorStoreConfigService.SettingsView settings = VectorStoreConfigService.SettingsView.defaults();
        settings = settings.withRuntime(new VectorStoreConfigService.RuntimeState("milvus", "es", false, null, "SUCCEEDED"));
        org.mockito.Mockito.when(config.getSettings()).thenReturn(settings);
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of("milvus", milvus));

        router.search(new VectorSearchQuery(List.of(1f), "q", 3, "u", List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC));

        verify(milvus).search(org.mockito.ArgumentMatchers.any(VectorSearchQuery.class));
    }

    @Test
    void preservesPreviousReadProviderWhenProviderIsMissing() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        org.mockito.Mockito.when(config.getSettings()).thenReturn(VectorStoreConfigService.SettingsView.defaults());
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of());

        List<VectorSearchResult> result = router.search(new VectorSearchQuery(List.of(1f), "q", 3, "u", List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC));

        assertEquals(List.of(), result);
    }

    @Test
    void fallsBackToEsWhenConfiguredMilvusAdapterIsUnavailable() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStore es = mock(VectorStore.class);
        VectorSearchResult result = new VectorSearchResult("id", "file", 0, "text", 0.9d,
                "user", null, true, null, null, "SEMANTIC");
        VectorSearchQuery query = new VectorSearchQuery(List.of(1f), "q", 3, "u", List.of(), true,
                VectorSearchQuery.SearchMode.SEMANTIC);
        org.mockito.Mockito.when(config.getSettings()).thenReturn(VectorStoreConfigService.SettingsView.defaults()
                .withRuntime(new VectorStoreConfigService.RuntimeState("milvus", "es", false, null, "SUCCEEDED")));
        org.mockito.Mockito.when(es.search(query)).thenReturn(List.of(result));
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of("es", es));

        assertEquals(List.of(result), router.search(query));
        verify(es).search(query);
    }

    @Test
    void strictProviderSearchDoesNotFallBackToEs() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStore es = mock(VectorStore.class);
        org.mockito.Mockito.when(config.getSettings()).thenReturn(VectorStoreConfigService.SettingsView.defaults());
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of("es", es));
        VectorSearchQuery query = new VectorSearchQuery(List.of(1f), "q", 3, "u", List.of(), true,
                VectorSearchQuery.SearchMode.SEMANTIC);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> router.searchOnProviderStrict("milvus", query));
        verify(es, org.mockito.Mockito.never()).search(query);
    }
}
