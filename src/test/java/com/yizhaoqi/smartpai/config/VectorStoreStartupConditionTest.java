package com.yizhaoqi.smartpai.config;

import io.milvus.v2.client.MilvusClientV2;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class VectorStoreStartupConditionTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(MilvusConfig.class, MilvusStartupValidator.class);

    @Test
    void disabledMilvusDoesNotCreateClientOrRequireEndpoint() {
        contextRunner
                .withPropertyValues("milvus.enabled=false", "milvus.endpoint=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(MilvusClientV2.class);
                    assertThat(context).doesNotHaveBean(MilvusStartupValidator.class);
        });
    }

    @Test
    void operationalLoggingConfigurationDoesNotEnableSensitivePayloadLogging() throws Exception {
        String logback = Files.readString(Path.of("src/main/resources/logback-spring.xml"));
        assertThat(logback).doesNotContain("%X{query}");
        assertThat(logback).doesNotContain("%X{vector}");
        assertThat(logback).doesNotContain("%X{password}");
        assertThat(logback).contains("com.yizhaoqi.smartpai.service.VectorStoreRouter");
    }
}
