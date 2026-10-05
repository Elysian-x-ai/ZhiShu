package com.yizhaoqi.smartpai.config;

import com.yizhaoqi.smartpai.vector.MilvusVectorStore;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MilvusStoreManagerTest {
    @Test
    void disabledManagerDoesNotCreateAClient() {
        MilvusStoreManager manager = new MilvusStoreManager(false, "", "", "default", 2,
                "COSINE", "default", () -> "aliyun:text-embedding-v4:2");

        assertFalse(manager.isAvailable());
        assertNull(manager.getStore());
        manager.close();
    }

    @Test
    void administratorRefreshRejectsInvalidEndpointBeforeOpeningAClient() {
        MilvusStoreManager manager = new MilvusStoreManager(false, "", "", "default", 2,
                "COSINE", "default", () -> "aliyun:text-embedding-v4:2");
        assertThrows(IllegalArgumentException.class, () -> manager.refresh(
                new MilvusStoreManager.ConnectionSettings(true, "localhost:19530", "", "default",
                        2, "COSINE", null)));
        manager.close();
    }
}
