package com.yizhaoqi.smartpai.repository;

import com.yizhaoqi.smartpai.model.VectorStoreConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface VectorStoreConfigRepository extends JpaRepository<VectorStoreConfig, Long> {
    Optional<VectorStoreConfig> findByProviderCode(String providerCode);
}
