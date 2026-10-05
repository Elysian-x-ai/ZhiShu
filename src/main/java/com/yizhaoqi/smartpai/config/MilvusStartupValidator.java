package com.yizhaoqi.smartpai.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Fails fast on an invalid enabled Milvus configuration before any vector writes run. */
@Component
@ConditionalOnProperty(name = "milvus.enabled", havingValue = "true")
public class MilvusStartupValidator {
    private final String endpoint;
    private final int dimension;

    public MilvusStartupValidator(@Value("${milvus.endpoint:}") String endpoint,
                                  @Value("${milvus.dimension:2048}") int dimension) {
        this.endpoint = endpoint;
        this.dimension = dimension;
    }

    @PostConstruct
    public void validate() {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalStateException("Milvus 已启用，但 milvus.endpoint 为空");
        }
        String normalized = endpoint.trim().toLowerCase();
        if (!(normalized.startsWith("http://") || normalized.startsWith("https://")
                || normalized.startsWith("tcp://"))) {
            throw new IllegalStateException("Milvus endpoint 必须使用 http(s):// 或 tcp:// 协议");
        }
        if (dimension <= 0) {
            throw new IllegalStateException("Milvus dimension 必须大于 0");
        }
    }
}
