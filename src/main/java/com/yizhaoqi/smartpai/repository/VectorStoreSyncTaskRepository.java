package com.yizhaoqi.smartpai.repository;

import com.yizhaoqi.smartpai.model.VectorStoreSyncTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Collection;

public interface VectorStoreSyncTaskRepository extends JpaRepository<VectorStoreSyncTask, Long> {
    Optional<VectorStoreSyncTask> findByIdempotencyKey(String idempotencyKey);

    List<VectorStoreSyncTask> findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
            String fileMd5, String targetProvider, VectorStoreSyncTask.OperationType operationType,
            Collection<VectorStoreSyncTask.Status> statuses);

    @Query("select t from VectorStoreSyncTask t where t.status = :status and (t.nextRetryAt is null or t.nextRetryAt <= :now) order by t.id asc")
    List<VectorStoreSyncTask> findDueTasks(@Param("now") LocalDateTime now,
                                           @Param("status") VectorStoreSyncTask.Status status);

    default List<VectorStoreSyncTask> findDueTasks(LocalDateTime now) {
        return findDueTasks(now, VectorStoreSyncTask.Status.PENDING);
    }

    long countByStatus(VectorStoreSyncTask.Status status);
}
