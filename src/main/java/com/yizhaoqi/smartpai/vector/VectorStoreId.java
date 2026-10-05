package com.yizhaoqi.smartpai.vector;

public final class VectorStoreId {
    private VectorStoreId() {
    }

    public static String stableId(String fileMd5, int chunkId, String modelVersion) {
        requireText(fileMd5, "fileMd5");
        requireText(modelVersion, "modelVersion");
        if (chunkId < 0) {
            throw new IllegalArgumentException("chunkId must be non-negative");
        }
        return fileMd5.trim() + ":" + chunkId + ":" + modelVersion.trim();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException(name + " must not contain whitespace");
        }
    }
}
