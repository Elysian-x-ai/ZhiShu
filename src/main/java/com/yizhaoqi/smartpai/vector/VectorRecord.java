package com.yizhaoqi.smartpai.vector;

import java.util.Arrays;

public record VectorRecord(
        String id,
        String fileMd5,
        int chunkId,
        String textContent,
        Integer pageNumber,
        String anchorText,
        float[] vector,
        String modelVersion,
        int dimension,
        String userId,
        String orgTag,
        boolean isPublic
) {
    public VectorRecord {
        requireText(id, "id");
        requireText(fileMd5, "fileMd5");
        requireText(modelVersion, "modelVersion");
        requireText(userId, "userId");
        if (chunkId < 0) {
            throw new IllegalArgumentException("chunkId must be non-negative");
        }
        if (textContent == null) {
            throw new IllegalArgumentException("textContent must not be null");
        }
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("vector must not be empty");
        }
        if (dimension <= 0 || vector.length != dimension) {
            throw new IllegalArgumentException("vector dimension does not match dimension");
        }
        vector = Arrays.copyOf(vector, vector.length);
    }

    @Override
    public float[] vector() {
        return Arrays.copyOf(vector, vector.length);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
