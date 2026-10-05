package com.yizhaoqi.smartpai.vector;

public record VectorStoreHealth(Status status, String message) {
    public enum Status {
        HEALTHY,
        UNAVAILABLE,
        DEGRADED
    }

    public static VectorStoreHealth healthy(String message) {
        return new VectorStoreHealth(Status.HEALTHY, message);
    }

    public static VectorStoreHealth unavailable(String message) {
        return new VectorStoreHealth(Status.UNAVAILABLE, message);
    }
}
