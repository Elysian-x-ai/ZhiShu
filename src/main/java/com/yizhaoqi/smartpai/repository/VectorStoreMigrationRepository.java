package com.yizhaoqi.smartpai.repository;

import com.yizhaoqi.smartpai.model.VectorStoreMigration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Set;

public interface VectorStoreMigrationRepository extends JpaRepository<VectorStoreMigration, Long> {
    java.util.Optional<VectorStoreMigration> findTopByOrderByUpdatedAtDesc();

    VectorStoreMigration findFirstByStatusInOrderByCreatedAtAsc(Set<VectorStoreMigration.Status> statuses);
}
