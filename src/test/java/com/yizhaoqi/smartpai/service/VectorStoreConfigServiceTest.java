package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.model.VectorStoreConfig;
import com.yizhaoqi.smartpai.repository.VectorStoreConfigRepository;
import com.yizhaoqi.smartpai.utils.SecretCryptoService;
import com.yizhaoqi.smartpai.config.MilvusStoreManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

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

    @Test
    void milvusRefreshFailureKeepsConfigurationButBlocksRuntimeCutover() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        MilvusStoreManager manager = mock(MilvusStoreManager.class);
        ObjectProvider<MilvusStoreManager> provider = mock(ObjectProvider.class);
        when(repository.findByProviderCode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(provider.getIfAvailable()).thenReturn(manager);
        doThrow(new IllegalStateException("milvus unavailable"))
                .when(manager).refresh(org.mockito.ArgumentMatchers.any(MilvusStoreManager.ConnectionSettings.class));

        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto, provider);
        VectorStoreConfigService.ProviderUpsertRequest milvus = new VectorStoreConfigService.ProviderUpsertRequest(
                "milvus", "http://localhost:19530", "default", "knowledge_base", 2048, "COSINE", null, true
        );

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.updateSettings(
                new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(milvus)), "admin"));
        org.junit.jupiter.api.Assertions.assertTrue(service.getSettings().providers().get("milvus").enabled());
        org.junit.jupiter.api.Assertions.assertFalse(service.getSettings().providers().get("milvus").active());
        verify(manager).disable();

        service.markMigrationSucceeded("admin");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.updateRuntime(
                new VectorStoreConfigService.RuntimeUpdateRequest("milvus", "milvus", false, null, null),
                "admin"));
    }

    @Test
    void persistsMilvusActiveStatusAfterSuccessfulRefresh() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        MilvusStoreManager manager = mock(MilvusStoreManager.class);
        ObjectProvider<MilvusStoreManager> provider = mock(ObjectProvider.class);
        VectorStoreConfig persisted = new VectorStoreConfig();
        persisted.setProviderCode("milvus");
        persisted.setActive(false);
        persisted.setUpdatedBy("admin");

        when(repository.findByProviderCode("milvus")).thenReturn(Optional.of(persisted));
        when(repository.findByProviderCode("es")).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(provider.getIfAvailable()).thenReturn(manager);

        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto, provider);
        service.updateSettings(new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(
                new VectorStoreConfigService.ProviderUpsertRequest("milvus", "http://localhost:19530", "default",
                        "knowledge_base", 2048, "COSINE", null, true))), "admin");

        org.junit.jupiter.api.Assertions.assertTrue(persisted.isActive());
    }

    @Test
    void failedMilvusRefreshDoesNotDisableAnExistingAdapter() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        MilvusStoreManager manager = mock(MilvusStoreManager.class);
        ObjectProvider<MilvusStoreManager> provider = mock(ObjectProvider.class);
        when(repository.findByProviderCode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(provider.getIfAvailable()).thenReturn(manager);
        when(manager.isAvailable()).thenReturn(true);
        doThrow(new IllegalStateException("new endpoint unavailable"))
                .when(manager).refresh(org.mockito.ArgumentMatchers.any(MilvusStoreManager.ConnectionSettings.class));

        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto, provider);
        VectorStoreConfigService.ProviderUpsertRequest milvus = new VectorStoreConfigService.ProviderUpsertRequest(
                "milvus", "http://new-host:19530", "default", "knowledge_base", 2048, "COSINE", null, true
        );
        service.updateSettings(new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(milvus)), "admin");

        org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).disable();
        org.junit.jupiter.api.Assertions.assertFalse(service.getSettings().providers().get("milvus").active());
    }

    @Test
    void allowsEsReadWriteWithMilvusShadowForDualWriteStage() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        MilvusStoreManager manager = mock(MilvusStoreManager.class);
        ObjectProvider<MilvusStoreManager> provider = mock(ObjectProvider.class);
        when(repository.findByProviderCode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(provider.getIfAvailable()).thenReturn(manager);
        when(manager.isReady()).thenReturn(true);
        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto, provider);
        service.updateSettings(new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(
                new VectorStoreConfigService.ProviderUpsertRequest("milvus", "http://localhost:19530", "default",
                        "knowledge_base", 2048, "COSINE", null, true))), "admin");

        VectorStoreConfigService.SettingsView settings = service.updateRuntime(
                new VectorStoreConfigService.RuntimeUpdateRequest("es", "es", true, "milvus", null), "admin");

        assertEquals("milvus", settings.runtime().shadowProvider());
        assertEquals("es", settings.runtime().readProvider());
    }

    @Test
    void persistsTargetModelVersionForMilvusProvider() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        when(repository.findAll()).thenReturn(List.of());
        when(repository.findByProviderCode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto);

        service.updateSettings(new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(
                new VectorStoreConfigService.ProviderUpsertRequest("milvus", "http://localhost:19530", "default",
                        "knowledge_base", 2048, "COSINE", null, true, "target:model:2048"))), "admin");

        assertEquals("target:model:2048", service.getSettings().providers().get("milvus").modelVersion());
        org.mockito.ArgumentCaptor<VectorStoreConfig> saved = org.mockito.ArgumentCaptor.forClass(VectorStoreConfig.class);
        verify(repository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertEquals("target:model:2048", saved.getAllValues().get(saved.getAllValues().size() - 1).getModelVersion());
    }

    @Test
    void allowsExplicitTargetModelDimensionForReembedding() {
        VectorStoreConfigRepository repository = mock(VectorStoreConfigRepository.class);
        SecretCryptoService crypto = mock(SecretCryptoService.class);
        when(repository.findAll()).thenReturn(List.of());
        when(repository.findByProviderCode(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(VectorStoreConfig.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        VectorStoreConfigService service = new VectorStoreConfigService(repository, crypto);

        service.updateSettings(new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(
                new VectorStoreConfigService.ProviderUpsertRequest("milvus", "http://localhost:19530", "default",
                        "knowledge_base", 3, "COSINE", null, true, "zhipu:embedding-3:3"))), "admin");

        assertEquals(3, service.getSettings().providers().get("milvus").dimension());
        assertEquals("zhipu:embedding-3:3", service.getSettings().providers().get("milvus").modelVersion());
    }
}
