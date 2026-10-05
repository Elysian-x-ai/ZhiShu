package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class VectorStoreRouterDualWriteTest {
    private static VectorRecord record() {
        return new VectorRecord("file-md5:0:model-v1", "file-md5", 0, "text", 1,
                "anchor", new float[]{0.1f, 0.2f}, "model-v1", 2, "user-1", "team-a", false);
    }

    private static VectorStoreConfigService config(boolean dualWrite) {
        VectorStoreConfigService service = mock(VectorStoreConfigService.class);
        VectorStoreConfigService.SettingsView settings = VectorStoreConfigService.SettingsView.defaults()
                .withRuntime(new VectorStoreConfigService.RuntimeState("es", "es", dualWrite, "milvus", "SUCCEEDED"));
        when(service.getSettings()).thenReturn(settings);
        return service;
    }

    @Test
    void primaryFailurePropagatesAndDoesNotEnqueueSecondaryCompensation() {
        VectorStore primary = mock(VectorStore.class);
        VectorStore secondary = mock(VectorStore.class);
        VectorStoreSyncTaskService sync = mock(VectorStoreSyncTaskService.class);
        doThrow(new IllegalStateException("primary unavailable")).when(primary).upsertBatch(any());
        VectorStoreRouter router = new VectorStoreRouter(config(true), Map.of("es", primary, "milvus", secondary), sync);

        assertThrows(IllegalStateException.class, () -> router.upsertBatch(List.of(record())));

        verify(primary).upsertBatch(any());
        verify(secondary, never()).upsertBatch(any());
        verify(sync, never()).enqueueUpsert(any(), any(), any(), any(), any());
    }

    @Test
    void secondaryFailureIsEnqueuedAfterPrimarySuccess() {
        VectorStore primary = mock(VectorStore.class);
        VectorStore secondary = mock(VectorStore.class);
        VectorStoreSyncTaskService sync = mock(VectorStoreSyncTaskService.class);
        doThrow(new IllegalStateException("secondary unavailable")).when(secondary).upsertBatch(any());
        VectorStoreRouter router = new VectorStoreRouter(config(true), Map.of("es", primary, "milvus", secondary), sync);

        router.upsertBatch(List.of(record()));

        verify(primary).upsertBatch(any());
        verify(secondary).upsertBatch(any());
        verify(sync).enqueueUpsert(org.mockito.ArgumentMatchers.eq("file-md5"), any(),
                org.mockito.ArgumentMatchers.eq("es"), org.mockito.ArgumentMatchers.eq("milvus"), any());
    }

    @Test
    void secondaryDeleteFailureUsesTheSameCompensationPath() {
        VectorStore primary = mock(VectorStore.class);
        VectorStore secondary = mock(VectorStore.class);
        VectorStoreSyncTaskService sync = mock(VectorStoreSyncTaskService.class);
        doThrow(new IllegalStateException("secondary unavailable")).when(secondary).deleteByFile(any());
        VectorStoreRouter router = new VectorStoreRouter(config(true), Map.of("es", primary, "milvus", secondary), sync);

        router.deleteByFile("file-md5");

        verify(primary).deleteByFile("file-md5");
        verify(secondary).deleteByFile("file-md5");
        verify(sync).enqueueDelete(org.mockito.ArgumentMatchers.eq("file-md5"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq("es"), org.mockito.ArgumentMatchers.eq("milvus"), any());
    }
}
