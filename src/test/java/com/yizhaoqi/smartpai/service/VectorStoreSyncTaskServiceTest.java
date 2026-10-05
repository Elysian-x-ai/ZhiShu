package com.yizhaoqi.smartpai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yizhaoqi.smartpai.model.VectorStoreSyncTask;
import com.yizhaoqi.smartpai.repository.VectorStoreSyncTaskRepository;
import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorStore;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class VectorStoreSyncTaskServiceTest {
    private static VectorRecord record() {
        return new VectorRecord("file-md5:0:model-v1", "file-md5", 0, "text", 1,
                "anchor", new float[]{0.1f, 0.2f}, "model-v1", 2, "user-1", "team-a", false);
    }

    @Test
    void repeatedSecondaryFailuresReuseOneIdempotentTask() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask saved = new VectorStoreSyncTask();
        doAnswer(invocation -> {
            VectorStoreSyncTask task = invocation.getArgument(0);
            if (task.getId() == null) {
                task.setId(17L);
            }
            return task;
        }).when(repository).save(any(VectorStoreSyncTask.class));
        when(repository.findByIdempotencyKey(any())).thenReturn(Optional.empty(), Optional.of(saved));

        VectorStoreSyncTask first = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("milvus unavailable"));
        VectorStoreSyncTask second = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("milvus unavailable"));

        assertSame(first, second);
        assertEquals(VectorStoreSyncTask.Status.PENDING, first.getStatus());
        verify(repository, org.mockito.Mockito.atLeastOnce()).save(first);
    }

    @Test
    void successfulRetryMarksPendingTaskComplete() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository, router, new ObjectMapper());
        VectorStoreSyncTask task = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("temporary"));
        task.setNextRetryAt(LocalDateTime.now().minusMinutes(1));
        when(repository.findDueTasks(any(LocalDateTime.class))).thenReturn(List.of(task));
        service.retryDueTasks();

        verify(router).upsertOnProvider(org.mockito.ArgumentMatchers.eq("milvus"), any());
        assertEquals(VectorStoreSyncTask.Status.SUCCEEDED, task.getStatus());
        verify(repository).save(task);
    }

    @Test
    void invalidDimensionFailureIsMarkedTerminalWithoutRetryLoop() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository, router, new ObjectMapper());
        VectorStoreSyncTask task = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalArgumentException("vector dimension does not match dimension"));
        task.setNextRetryAt(LocalDateTime.now().minusMinutes(1));
        when(repository.findDueTasks(any(LocalDateTime.class))).thenReturn(List.of(task));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("vector dimension does not match dimension"))
                .when(router).upsertOnProvider(any(), any());

        service.retryDueTasks();

        assertEquals(VectorStoreSyncTask.Status.FAILED, task.getStatus());
        verify(repository).save(task);
    }

    @Test
    void retryKeepsOriginalFailureWhileRecordingLatestFailure() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository, router, new ObjectMapper());
        VectorStoreSyncTask task = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("first outage"));
        task.setNextRetryAt(LocalDateTime.now().minusMinutes(1));
        when(repository.findDueTasks(any(LocalDateTime.class))).thenReturn(List.of(task));
        org.mockito.Mockito.doThrow(new IllegalStateException("second outage"))
                .when(router).upsertOnProvider(any(), any());

        service.retryDueTasks();

        org.junit.jupiter.api.Assertions.assertTrue(task.getLastError().contains("first outage"));
        org.junit.jupiter.api.Assertions.assertTrue(task.getLastError().contains("second outage"));
    }

    @Test
    void deleteCancelsPendingUpsertForTheSameFileAndTarget() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask pendingUpsert = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("temporary"));
        pendingUpsert.setStatus(VectorStoreSyncTask.Status.PENDING);
        pendingUpsert.setNextRetryAt(LocalDateTime.now().plusMinutes(5));
        when(repository.findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
                "file-md5", "milvus", VectorStoreSyncTask.OperationType.UPSERT,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(pendingUpsert));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        service.enqueueDelete("file-md5", null, "es", "milvus", new IllegalStateException("delete outage"));

        assertEquals(VectorStoreSyncTask.Status.CANCELLED, pendingUpsert.getStatus());
        assertEquals(null, pendingUpsert.getNextRetryAt());
    }

    @Test
    void userScopedDeleteKeepsAnotherUsersPendingVectors() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask pendingUpsert = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("temporary"));
        pendingUpsert.setStatus(VectorStoreSyncTask.Status.PENDING);
        pendingUpsert.setNextRetryAt(LocalDateTime.now().plusMinutes(5));
        when(repository.findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
                "file-md5", "milvus", VectorStoreSyncTask.OperationType.UPSERT,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(pendingUpsert));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        service.enqueueDelete("file-md5", "another-user", "es", "milvus",
                new IllegalStateException("delete outage"));

        assertEquals(VectorStoreSyncTask.Status.CANCELLED, pendingUpsert.getStatus());
        ArgumentCaptor<VectorStoreSyncTask> saved = ArgumentCaptor.forClass(VectorStoreSyncTask.class);
        verify(repository, atLeastOnce()).save(saved.capture());
        org.junit.jupiter.api.Assertions.assertTrue(saved.getAllValues().stream()
                .anyMatch(task -> task.getStatus() == VectorStoreSyncTask.Status.PENDING
                        && task.getRecordsJson().contains("user-1")));
    }

    @Test
    void cancelledUpsertCannotBeResurrectedByAStaleDuplicate() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask pendingUpsert = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("temporary"));
        pendingUpsert.setStatus(VectorStoreSyncTask.Status.PENDING);
        pendingUpsert.setNextRetryAt(LocalDateTime.now().plusMinutes(5));
        when(repository.findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
                "file-md5", "milvus", VectorStoreSyncTask.OperationType.UPSERT,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(pendingUpsert));
        when(repository.findByIdempotencyKey(pendingUpsert.getIdempotencyKey()))
                .thenReturn(Optional.of(pendingUpsert));
        when(repository.findByIdempotencyKey(org.mockito.ArgumentMatchers.argThat(key ->
                !pendingUpsert.getIdempotencyKey().equals(key)))).thenReturn(Optional.empty());
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        service.enqueueDelete("file-md5", null, "es", "milvus",
                new IllegalStateException("delete outage"));
        service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("stale upsert"));

        assertEquals(VectorStoreSyncTask.Status.CANCELLED, pendingUpsert.getStatus());
    }

    @Test
    void terminalTaskStartsANewGenerationForALaterFailure() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask succeeded = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("old failure"));
        succeeded.setStatus(VectorStoreSyncTask.Status.SUCCEEDED);
        when(repository.findByIdempotencyKey(any())).thenReturn(Optional.of(succeeded));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        VectorStoreSyncTask next = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("new failure"));

        org.junit.jupiter.api.Assertions.assertNotEquals(succeeded.getIdempotencyKey(), next.getIdempotencyKey());
        assertEquals(VectorStoreSyncTask.Status.PENDING, next.getStatus());
    }

    @Test
    void retryReconcilesDeleteCreatedWhileUpsertWasInFlight() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreRouter router = mock(VectorStoreRouter.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository, router, new ObjectMapper());
        VectorStoreSyncTask task = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("temporary"));
        task.setId(1L);
        task.setNextRetryAt(LocalDateTime.now().minusMinutes(1));
        VectorStoreSyncTask delete = new VectorStoreSyncTask();
        delete.setId(2L);
        delete.setFileMd5("file-md5");
        delete.setTargetProvider("milvus");
        delete.setOperationType(VectorStoreSyncTask.OperationType.DELETE);
        delete.setStatus(VectorStoreSyncTask.Status.SUCCEEDED);
        when(repository.findDueTasks(any(LocalDateTime.class))).thenReturn(List.of(task));
        when(repository.findLatestDeletes("file-md5", "milvus", VectorStoreSyncTask.OperationType.DELETE))
                .thenReturn(List.of(), List.of(delete));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        service.retryDueTasks();

        verify(router).upsertOnProvider(org.mockito.ArgumentMatchers.eq("milvus"), any());
        verify(router).deleteOnProvider("milvus", "file-md5", null);
        assertEquals(VectorStoreSyncTask.Status.SUCCEEDED, task.getStatus());
    }

    @Test
    void activeDeleteSuppressesLateUpsertForTheDeletedUser() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask delete = new VectorStoreSyncTask();
        delete.setId(2L);
        delete.setFileMd5("file-md5");
        delete.setTargetProvider("milvus");
        delete.setOperationType(VectorStoreSyncTask.OperationType.DELETE);
        delete.setUserId("user-1");
        delete.setStatus(VectorStoreSyncTask.Status.PENDING);
        when(repository.findActiveDeletes("file-md5", "milvus", VectorStoreSyncTask.OperationType.DELETE,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(delete));

        VectorStoreSyncTask suppressed = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("stale upsert"));

        assertEquals(VectorStoreSyncTask.Status.CANCELLED, suppressed.getStatus());
        verify(repository, org.mockito.Mockito.never()).save(any(VectorStoreSyncTask.class));
    }

    @Test
    void upsertSavedAfterDeleteScanIsCancelledByTheNewerTombstone() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask delete = new VectorStoreSyncTask();
        delete.setId(2L);
        delete.setFileMd5("file-md5");
        delete.setTargetProvider("milvus");
        delete.setOperationType(VectorStoreSyncTask.OperationType.DELETE);
        delete.setStatus(VectorStoreSyncTask.Status.PENDING);
        when(repository.findActiveDeletes("file-md5", "milvus", VectorStoreSyncTask.OperationType.DELETE,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(), List.of(delete));
        doAnswer(invocation -> {
            VectorStoreSyncTask task = invocation.getArgument(0);
            if (task.getId() == null) {
                task.setId(1L);
            }
            return task;
        }).when(repository).save(any(VectorStoreSyncTask.class));

        VectorStoreSyncTask upsert = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("upsert outage"));

        assertEquals(VectorStoreSyncTask.Status.CANCELLED, upsert.getStatus());
        assertEquals(null, upsert.getNextRetryAt());
    }

    @Test
    void deleteFlushesTombstoneBeforeCancellingPendingUpserts() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask pendingUpsert = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("upsert outage"));
        pendingUpsert.setStatus(VectorStoreSyncTask.Status.PENDING);
        when(repository.findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
                "file-md5", "milvus", VectorStoreSyncTask.OperationType.UPSERT,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING)))
                .thenReturn(List.of(pendingUpsert));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        service.enqueueDelete("file-md5", null, "es", "milvus", new IllegalStateException("delete outage"));

        InOrder order = inOrder(repository);
        order.verify(repository).save(any(VectorStoreSyncTask.class));
        order.verify(repository).flush();
        order.verify(repository).findByFileMd5AndTargetProviderAndOperationTypeAndStatusIn(
                "file-md5", "milvus", VectorStoreSyncTask.OperationType.UPSERT,
                Set.of(VectorStoreSyncTask.Status.PENDING, VectorStoreSyncTask.Status.RUNNING));
    }

    @Test
    void laterFailureDoesNotReuseSuccessfulHistoricalTaskGeneration() {
        VectorStoreSyncTaskRepository repository = mock(VectorStoreSyncTaskRepository.class);
        VectorStoreSyncTaskService service = new VectorStoreSyncTaskService(repository,
                mock(VectorStoreRouter.class), new ObjectMapper());
        VectorStoreSyncTask historical = service.newUpsertTask("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("old outage"));
        historical.setStatus(VectorStoreSyncTask.Status.SUCCEEDED);
        when(repository.findByIdempotencyKey(any())).thenReturn(Optional.of(historical));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(VectorStoreSyncTask.class));

        VectorStoreSyncTask next = service.enqueueUpsert("file-md5", List.of(record()), "es", "milvus",
                new IllegalStateException("new outage"));

        org.junit.jupiter.api.Assertions.assertNotEquals(historical.getIdempotencyKey(), next.getIdempotencyKey());
        assertEquals(VectorStoreSyncTask.Status.PENDING, next.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals("new outage", next.getLastError());
    }
}
