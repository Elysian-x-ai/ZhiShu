package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreConfig;
import com.yizhaoqi.smartpai.repository.VectorStoreConfigRepository;
import com.yizhaoqi.smartpai.utils.SecretCryptoService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VectorStoreConfigServiceTest {
    @Test
    void defaultsToEnabledEsOnlyRuntime() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        when(repository.findAll()).thenReturn(List.of());
        VectorStoreConfigService service = new VectorStoreConfigService(repository, mock(SecretCryptoService.class));

        service.reloadSettings();

        assertEquals("es", service.getSettings().runtime().readProvider());
        assertEquals("es", service.getSettings().runtime().writeProvider());
        assertEquals("IDLE", service.getSettings().runtime().migrationStatus());
        assertEquals(true, service.getSettings().providers().get("es").enabled());
    }

    @Test
    void rejectsCutoverToDisabledProvider() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        when(repository.findAll()).thenReturn(List.of());
        VectorStoreConfigService service = new VectorStoreConfigService(repository, mock(SecretCryptoService.class));

        assertThrows(IllegalArgumentException.class, () -> service.updateRuntime(
                new VectorStoreConfigService.RuntimeUpdateRequest("milvus", "milvus", false, null, "SUCCEEDED"),
                "admin"));
    }

    @Test
    void rejectsDimensionMismatchForEnabledProvider() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        when(repository.findAll()).thenReturn(List.of());
        VectorStoreConfigService service = new VectorStoreConfigService(repository, mock(SecretCryptoService.class));

        VectorStoreConfigService.ProviderUpsertRequest milvus = new VectorStoreConfigService.ProviderUpsertRequest(
                "milvus", "http://localhost:19530", "default", "knowledge_base", 1024, "COSINE", null, true
        );
        assertThrows(IllegalArgumentException.class, () -> service.updateSettings(
                new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(milvus)), "admin"));
    }

    @Test
    void doesNotAllowRuntimeRequestToForgeSuccessfulMigration() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        when(repository.findAll()).thenReturn(List.of());
        VectorStoreConfigService service = new VectorStoreConfigService(repository, mock(SecretCryptoService.class));

        assertThrows(IllegalArgumentException.class, () -> service.updateRuntime(
                new VectorStoreConfigService.RuntimeUpdateRequest("es", "es", false, "milvus", "SUCCEEDED"),
                "admin"));
    }
}
