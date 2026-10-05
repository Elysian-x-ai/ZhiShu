package com.yizhaoqi.smartpai.repository;

import com.yizhaoqi.smartpai.model.VectorStoreSyncTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Collection;

public interface VectorStoreSyncTaskRepository extends JpaRepository<VectorStoreSyncTask, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<VectorStoreSyncTask> findByIdempotencyKey(String idempotencyKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from VectorStoreSyncTask t where t.fileMd5 = :fileMd5 "
            + "and t.targetProvider = :targetProvider and t.operationType = :operationType "
            + "and t.status in :statuses order by t.id asc")
    List<VectorStoreSyncTask> findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
            @Param("fileMd5") String fileMd5, @Param("targetProvider") String targetProvider,
            @Param("operationType") VectorStoreSyncTask.OperationType operationType,
            @Param("statuses") Collection<VectorStoreSyncTask.Status> statuses);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select t from VectorStoreSyncTask t where t.fileMd5 = :fileMd5 "
            + "and t.targetProvider = :targetProvider and t.operationType = :operationType "
            + "and t.status in :statuses order by t.id desc")
    List<VectorStoreSyncTask> findActiveDeletes(@Param("fileMd5") String fileMd5,
                                                @Param("targetProvider") String targetProvider,
                                                @Param("operationType") VectorStoreSyncTask.OperationType operationType,
                                                @Param("statuses") Collection<VectorStoreSyncTask.Status> statuses);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select t from VectorStoreSyncTask t where t.fileMd5 = :fileMd5 "
            + "and t.targetProvider = :targetProvider and t.operationType = :operationType order by t.id desc")
    List<VectorStoreSyncTask> findLatestDeletes(@Param("fileMd5") String fileMd5,
                                                @Param("targetProvider") String targetProvider,
                                                @Param("operationType") VectorStoreSyncTask.OperationType operationType);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from VectorStoreSyncTask t where t.status = :status and (t.nextRetryAt is null or t.nextRetryAt <= :now) order by t.id asc")
    List<VectorStoreSyncTask> findDueTasks(@Param("now") LocalDateTime now,
                                           @Param("status") VectorStoreSyncTask.Status status);

    default List<VectorStoreSyncTask> findDueTasks(LocalDateTime now) {
        return findDueTasks(now, VectorStoreSyncTask.Status.PENDING);
    }

    long countByStatus(VectorStoreSyncTask.Status status);
}
