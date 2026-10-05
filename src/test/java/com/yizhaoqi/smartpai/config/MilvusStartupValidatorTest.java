package com.yizhaoqi.smartpai.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MilvusStartupValidatorTest {
    @Test
    void acceptsValidMilvusEndpointAndDimension() {
        assertDoesNotThrow(() -> new MilvusStartupValidator("http://localhost:19530", 2048).validate());
    }

    @Test
    void rejectsInvalidEndpointOrDimension() {
        assertThrows(IllegalStateException.class,
                () -> new MilvusStartupValidator("localhost:19530", 2048).validate());
        assertThrows(IllegalStateException.class,
                () -> new MilvusStartupValidator("http://localhost:19530", 0).validate());
    }
}
