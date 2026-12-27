package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.board.api.PresignTaskAttachmentRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.storage.AttachmentContentValidator;
import io.devflow.board.internal.storage.DisabledObjectStorageClient;
import io.devflow.board.internal.storage.StorageProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class TaskAttachmentServiceUnitTest {

    @Test
    @SuppressWarnings("unchecked")
    void presignShortCircuitsWhenStorageDisabledWithoutInsertingPendingRow() {
        TaskAttachmentRepository attachmentRepo = mock(TaskAttachmentRepository.class);
        TaskRepository taskRepo = mock(TaskRepository.class);
        BoardRepository boardRepo = mock(BoardRepository.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        WorkspaceMembershipPermissionService permissionService = mock(WorkspaceMembershipPermissionService.class);
        WorkspaceAttachmentLock workspaceLock = mock(WorkspaceAttachmentLock.class);
        BoardAuditService auditService = mock(BoardAuditService.class);
        BoardRealtimePublisher realtimePublisher = mock(BoardRealtimePublisher.class);
        TaskAttachmentMetrics metrics = mock(TaskAttachmentMetrics.class);
        AttachmentDeletionWorker deletionWorker = mock(AttachmentDeletionWorker.class);
        StorageProperties properties = new StorageProperties();
        properties.setEnabled(false);

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.systemUTC());

        TaskAttachmentService service = new TaskAttachmentService(
                attachmentRepo, taskRepo, boardRepo, actorProvider, permissionService, workspaceLock,
                auditService, realtimePublisher, new TaskAttachmentRateLimiter(properties), metrics,
                new AttachmentContentValidator(), new DisabledObjectStorageClient(), deletionWorker,
                properties, txManager, clockProvider);

        UUID actorId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        BoardEntity board = mock(BoardEntity.class);
        when(board.getId()).thenReturn(boardId);
        when(board.getWorkspaceId()).thenReturn(workspaceId);
        when(board.isArchived()).thenReturn(false);
        ColumnEntity column = mock(ColumnEntity.class);
        when(column.getBoard()).thenReturn(board);
        when(column.getId()).thenReturn(UUID.randomUUID());
        TaskEntity task = mock(TaskEntity.class);
        when(task.getId()).thenReturn(taskId);
        when(task.getColumn()).thenReturn(column);
        when(task.isArchived()).thenReturn(false);

        when(actorProvider.requireUserId()).thenReturn(actorId);
        when(taskRepo.findBoardIdByTaskId(taskId)).thenReturn(Optional.of(boardId));
        when(boardRepo.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(boardRepo.findByIdForUpdate(boardId)).thenReturn(Optional.of(board));
        when(taskRepo.findTaskWithBoard(taskId)).thenReturn(Optional.of(task));

        // Non-member still receives generic 404 (IDOR protection) even when storage is disabled.
        when(permissionService.isMember(actorId, workspaceId)).thenReturn(false);
        assertThatThrownBy(() -> service.presignUpload(
                taskId, new PresignTaskAttachmentRequest("doc.pdf", "application/pdf", 128L)))
                .isInstanceOf(BoardApiException.class)
                .satisfies(err -> assertThat(((BoardApiException) err).status()).isEqualTo(HttpStatus.NOT_FOUND));

        // Active member receives 503 STORAGE_UNAVAILABLE without writing any PENDING row.
        when(permissionService.isMember(actorId, workspaceId)).thenReturn(true);
        assertThatThrownBy(() -> service.presignUpload(
                taskId, new PresignTaskAttachmentRequest("doc.pdf", "application/pdf", 128L)))
                .isInstanceOf(BoardApiException.class)
                .satisfies(err -> {
                    BoardApiException api = (BoardApiException) err;
                    assertThat(api.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.code()).isEqualTo("STORAGE_UNAVAILABLE");
                });
        verify(attachmentRepo, never()).saveAndFlush(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void discardPendingNeverDeletesOrQueuesCommittedReadyRow() {
        TaskAttachmentRepository attachmentRepo = mock(TaskAttachmentRepository.class);
        TaskRepository taskRepo = mock(TaskRepository.class);
        BoardRepository boardRepo = mock(BoardRepository.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        WorkspaceMembershipPermissionService permissionService = mock(WorkspaceMembershipPermissionService.class);
        WorkspaceAttachmentLock workspaceLock = mock(WorkspaceAttachmentLock.class);
        BoardAuditService auditService = mock(BoardAuditService.class);
        BoardRealtimePublisher realtimePublisher = mock(BoardRealtimePublisher.class);
        TaskAttachmentMetrics metrics = mock(TaskAttachmentMetrics.class);
        AttachmentDeletionWorker deletionWorker = mock(AttachmentDeletionWorker.class);
        StorageProperties properties = new StorageProperties();

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.systemUTC());

        TaskAttachmentService service = new TaskAttachmentService(
                attachmentRepo, taskRepo, boardRepo, actorProvider, permissionService, workspaceLock,
                auditService, realtimePublisher, new TaskAttachmentRateLimiter(properties), metrics,
                new AttachmentContentValidator(), new DisabledObjectStorageClient(), deletionWorker,
                properties, txManager, clockProvider);

        UUID attachmentId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        TaskAttachmentEntity readyRow = mock(TaskAttachmentEntity.class);
        when(readyRow.getId()).thenReturn(attachmentId);
        when(readyRow.getStatus()).thenReturn(TaskAttachmentStatus.READY);
        when(readyRow.getWorkspaceId()).thenReturn(workspaceId);
        when(readyRow.getObjectKey()).thenReturn("workspaces/" + workspaceId + "/tasks/" + taskId + "/" + attachmentId);
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.of(readyRow));

        service.discardPendingAndQueueObjectDeletion(attachmentId, taskId, true);

        verify(attachmentRepo, never()).deleteIfPending(any());
        verify(deletionWorker, never()).enqueueObject(any(), any());
        verify(deletionWorker, never()).enqueueObject(any(), any(), any());

        // Even if the row appeared PENDING when loaded, if conditional deleteIfPending returns 0
        // (lost race), no deletion outbox entry is queued.
        TaskAttachmentEntity racingRow = mock(TaskAttachmentEntity.class);
        when(racingRow.getId()).thenReturn(attachmentId);
        when(racingRow.getStatus()).thenReturn(TaskAttachmentStatus.PENDING);
        when(racingRow.getWorkspaceId()).thenReturn(workspaceId);
        when(racingRow.getObjectKey()).thenReturn("workspaces/" + workspaceId + "/tasks/" + taskId + "/" + attachmentId);
        when(racingRow.getExpiresAt()).thenReturn(Instant.now().plusSeconds(60));
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.of(racingRow));
        when(attachmentRepo.deleteIfPending(attachmentId)).thenReturn(0);

        service.discardPendingAndQueueObjectDeletion(attachmentId, taskId, true);

        verify(deletionWorker, never()).enqueueObject(any(), any());
        verify(deletionWorker, never()).enqueueObject(any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void compensateCopiedPermanentObjectRespectsReadyAndDeletesPendingBeforeEnqueuing() {
        Instant fixedNow = Instant.parse("2026-12-13T05:00:00Z");
        TaskAttachmentRepository attachmentRepo = mock(TaskAttachmentRepository.class);
        TaskRepository taskRepo = mock(TaskRepository.class);
        BoardRepository boardRepo = mock(BoardRepository.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        WorkspaceMembershipPermissionService permissionService = mock(WorkspaceMembershipPermissionService.class);
        WorkspaceAttachmentLock workspaceLock = mock(WorkspaceAttachmentLock.class);
        BoardAuditService auditService = mock(BoardAuditService.class);
        BoardRealtimePublisher realtimePublisher = mock(BoardRealtimePublisher.class);
        TaskAttachmentMetrics metrics = mock(TaskAttachmentMetrics.class);
        AttachmentDeletionWorker deletionWorker = mock(AttachmentDeletionWorker.class);
        StorageProperties properties = new StorageProperties();

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.fixed(fixedNow, ZoneOffset.UTC));

        TaskAttachmentService service = new TaskAttachmentService(
                attachmentRepo, taskRepo, boardRepo, actorProvider, permissionService, workspaceLock,
                auditService, realtimePublisher, new TaskAttachmentRateLimiter(properties), metrics,
                new AttachmentContentValidator(), new DisabledObjectStorageClient(), deletionWorker,
                properties, txManager, clockProvider);

        UUID attachmentId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        String permanentKey = "workspaces/" + workspaceId + "/tasks/" + taskId + "/" + attachmentId;
        String stagingKey = "staging/" + permanentKey;

        // (a) Row already READY -> do nothing (never delete or enqueue permanent key).
        TaskAttachmentEntity readyRow = mock(TaskAttachmentEntity.class);
        when(readyRow.getId()).thenReturn(attachmentId);
        when(readyRow.getStatus()).thenReturn(TaskAttachmentStatus.READY);
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.of(readyRow));

        service.compensateCopiedPermanentObjectIfNotReady(attachmentId, taskId, permanentKey, workspaceId);

        verify(attachmentRepo, never()).deleteIfPending(any());
        verify(deletionWorker, never()).enqueueObject(any(), any());
        verify(deletionWorker, never()).enqueueObject(any(), any(), any());

        // (b) Row is PENDING and deleteIfPending returns 0 (lost race) -> enqueue nothing.
        reset(deletionWorker, attachmentRepo);
        TaskAttachmentEntity pendingLostRace = mock(TaskAttachmentEntity.class);
        when(pendingLostRace.getId()).thenReturn(attachmentId);
        when(pendingLostRace.getStatus()).thenReturn(TaskAttachmentStatus.PENDING);
        when(pendingLostRace.getWorkspaceId()).thenReturn(workspaceId);
        when(pendingLostRace.getObjectKey()).thenReturn(permanentKey);
        when(pendingLostRace.getExpiresAt()).thenReturn(fixedNow.plusSeconds(120));
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.of(pendingLostRace));
        when(attachmentRepo.deleteIfPending(attachmentId)).thenReturn(0);

        service.compensateCopiedPermanentObjectIfNotReady(attachmentId, taskId, permanentKey, workspaceId);

        verify(attachmentRepo).deleteIfPending(attachmentId);
        verify(deletionWorker, never()).enqueueObject(any(), any());
        verify(deletionWorker, never()).enqueueObject(any(), any(), any());

        // (c) Row is PENDING and deleteIfPending returns 1 -> enqueue permanentKey at now + stagingKey at expiresAt+5s.
        reset(deletionWorker, attachmentRepo);
        Instant futureExpiry = fixedNow.plusSeconds(120);
        TaskAttachmentEntity pendingRow = mock(TaskAttachmentEntity.class);
        when(pendingRow.getId()).thenReturn(attachmentId);
        when(pendingRow.getStatus()).thenReturn(TaskAttachmentStatus.PENDING);
        when(pendingRow.getWorkspaceId()).thenReturn(workspaceId);
        when(pendingRow.getObjectKey()).thenReturn(permanentKey);
        when(pendingRow.getExpiresAt()).thenReturn(futureExpiry);
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.of(pendingRow));
        when(attachmentRepo.deleteIfPending(attachmentId)).thenReturn(1);

        service.compensateCopiedPermanentObjectIfNotReady(attachmentId, taskId, permanentKey, workspaceId);

        verify(attachmentRepo).deleteIfPending(attachmentId);
        verify(deletionWorker).enqueueObject(eq(permanentKey), eq(workspaceId),
                eq(fixedNow.plus(AttachmentDeletionWorker.LATE_COPY_GRACE)));
        verify(deletionWorker).enqueueObject(
                eq(stagingKey),
                eq(workspaceId),
                eq(futureExpiry.plus(AttachmentDeletionWorker.STAGING_CLEANUP_GRACE)));

        // (d) Row missing -> enqueue permanentKey only.
        reset(deletionWorker, attachmentRepo);
        when(attachmentRepo.findByIdAndTaskIdForUpdate(attachmentId, taskId)).thenReturn(Optional.empty());

        service.compensateCopiedPermanentObjectIfNotReady(attachmentId, taskId, permanentKey, workspaceId);

        verify(attachmentRepo, never()).deleteIfPending(any());
        verify(deletionWorker).enqueueObject(permanentKey, workspaceId);
    }
}
