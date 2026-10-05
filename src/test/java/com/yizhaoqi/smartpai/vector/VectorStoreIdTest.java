package com.yizhaoqi.smartpai.vector;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;

class VectorStoreIdTest {
    @Test
    void sameVectorIdentityProducesSameStableId() {
        assertEquals("abc123:4:text-embedding-v4", VectorStoreId.stableId("abc123", 4, "text-embedding-v4"));
        assertEquals(VectorStoreId.stableId("abc123", 4, "text-embedding-v4"), VectorStoreId.stableId("abc123", 4, "text-embedding-v4"));
    }

    @Test
    void changingAnyIdentityPartChangesStableId() {
        String base = VectorStoreId.stableId("abc123", 4, "text-embedding-v4");
        assertNotEquals(base, VectorStoreId.stableId("def456", 4, "text-embedding-v4"));
        assertNotEquals(base, VectorStoreId.stableId("abc123", 5, "text-embedding-v4"));
        assertNotEquals(base, VectorStoreId.stableId("abc123", 4, "text-embedding-v3"));
    }

    @Test
    void blankIdentityPartIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> VectorStoreId.stableId(" ", 1, "model"));
        assertThrows(IllegalArgumentException.class, () -> VectorStoreId.stableId("file", 1, " "));
        assertThrows(IllegalArgumentException.class, () -> VectorStoreId.stableId(null, 1, "model"));
    }

    @Test
    void stableIdContainsNoWhitespace() {
        String id = VectorStoreId.stableId("file-md5", 1, "model-v1");
        assertFalse(id.chars().anyMatch(Character::isWhitespace));
    }
}
