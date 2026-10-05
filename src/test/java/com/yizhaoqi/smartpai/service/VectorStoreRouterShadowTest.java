package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import com.yizhaoqi.smartpai.vector.VectorStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VectorStoreRouterShadowTest {
    @Test
    void executesShadowSearchAsynchronouslyAndRecordsOverlap() {
        VectorStoreConfigService config = mock(VectorStoreConfigService.class);
        VectorStore primary = mock(VectorStore.class);
        VectorStore shadow = mock(VectorStore.class);
        VectorStoreConfigService.SettingsView settings = VectorStoreConfigService.SettingsView.defaults()
                .withRuntime(new VectorStoreConfigService.RuntimeState("es", "es", true, "milvus", "SUCCEEDED"));
        when(config.getSettings()).thenReturn(settings);
        VectorSearchResult result = new VectorSearchResult("id", "file", 0, "text", 1d,
                "user", null, true, null, null, "SEMANTIC");
        when(primary.search(any())).thenReturn(List.of(result));
        when(shadow.search(any())).thenReturn(List.of(result));
        VectorStoreMetrics metrics = new VectorStoreMetrics();
        VectorStoreRouter router = new VectorStoreRouter(config, Map.of("es", primary, "milvus", shadow), null, metrics);

        List<VectorSearchResult> results = router.search(new VectorSearchQuery(List.of(1f), "q", 3,
                "user", List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC));

        assertEquals(List.of(result), results);
        verify(shadow, timeout(1000)).search(any());
        long deadline = System.currentTimeMillis() + 1000;
        while (metrics.snapshot().resultOverlap().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.yield();
        }
        assertEquals(1d, metrics.snapshot().resultOverlap().get("es->milvus"), 0.0001d);
    }
}
