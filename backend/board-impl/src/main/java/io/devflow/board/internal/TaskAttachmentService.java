package io.devflow.board.internal;

import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ConfirmTaskAttachmentRequest;
import io.devflow.board.api.PresignTaskAttachmentRequest;
import io.devflow.board.api.PresignTaskAttachmentResponse;
import io.devflow.board.api.TaskAttachmentDownloadResponse;
import io.devflow.board.api.TaskAttachmentListResponse;
import io.devflow.board.api.TaskAttachmentResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.storage.AttachmentContentValidator;
import io.devflow.board.internal.storage.ObjectNotFoundException;
import io.devflow.board.internal.storage.ObjectPreconditionFailedException;
import io.devflow.board.internal.storage.ObjectStorageClient;
import io.devflow.board.internal.storage.ObjectStorageException;
import io.devflow.board.internal.storage.StorageProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Two-phase presigned upload, ETag-pinned staging promotion, presigned download, and deletion service (T-067).
 *
 * <p>Clients only ever receive presigned PUT URLs for {@code staging/<objectKey>}. During confirmation the server
 * inspects leading magic bytes with {@code If-Match: eTag} and copies the verified object to immutable
 * {@code <objectKey>} via {@code CopySourceIfMatch}, strictly outside any database transaction (T-050).
 */
@Service
public class TaskAttachmentService {

    static final String STAGING_PREFIX = "staging/";
    private static final Logger log = LoggerFactory.getLogger(TaskAttachmentService.class);

    private final TaskAttachmentRepository attachmentRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final WorkspaceAttachmentLock workspaceAttachmentLock;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskAttachmentRateLimiter rateLimiter;
    private final TaskAttachmentMetrics metrics;
    private final AttachmentContentValidator contentValidator;
    private final ObjectStorageClient objectStorageClient;
    private final AttachmentDeletionWorker deletionWorker;
    private final StorageProperties storageProperties;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final Clock clock;

    public TaskAttachmentService(
            TaskAttachmentRepository attachmentRepository,
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            WorkspaceAttachmentLock workspaceAttachmentLock,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            TaskAttachmentRateLimiter rateLimiter,
            TaskAttachmentMetrics metrics,
            AttachmentContentValidator contentValidator,
            ObjectStorageClient objectStorageClient,
            AttachmentDeletionWorker deletionWorker,
            StorageProperties storageProperties,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider) {
        this.attachmentRepository = attachmentRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.workspaceAttachmentLock = workspaceAttachmentLock;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
        this.contentValidator = contentValidator;
        this.objectStorageClient = objectStorageClient;
        this.deletionWorker = deletionWorker;
        this.storageProperties = storageProperties;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setReadOnly(true);
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    /** Split Board calls this before an attachment route: a storage that is off or down answers 503. */
    public void requireStorage() {
        try {
            objectStorageClient.requireAvailable();
        } catch (ObjectStorageException exception) {
            throw storageUnavailable();
        }
    }

    public PresignTaskAttachmentResponse presignUpload(UUID taskId, PresignTaskAttachmentRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkMutation(actorId);
            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Attachment metadata is required.");
            }
            AttachmentContentValidator.ValidatedPresignMetadata metadata = contentValidator.validatePresignMetadata(
                    request.filename(), request.contentType(), request.byteSize(), storageProperties.getMaxFileBytes());

            ReservedAttachment reserved = writeTx.execute(status -> {
                // Lock order: UserWriteLock (via requireMember) -> WorkspaceAttachmentLock -> Board row lock.
                TaskContext context = lockWorkspaceAndWritableTask(taskId, actorId);
                if (!storageProperties.isEnabled()) {
                    throw storageUnavailable();
                }
                Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

                long activeCount = attachmentRepository.countActiveForTask(taskId, now);
                if (activeCount >= storageProperties.getMaxAttachmentsPerTask()) {
                    throw BoardApiException.conflict("TASK_ATTACHMENT_LIMIT_REACHED",
                            "This task has reached the maximum of "
                                    + storageProperties.getMaxAttachmentsPerTask() + " attachments.");
                }

                long usedBytes = attachmentRepository.sumActiveBytesForWorkspace(context.workspaceId(), now);
                long quotaBytes = storageProperties.getWorkspaceQuotaBytes();
                if (metadata.byteSize() > quotaBytes - usedBytes) {
                    throw BoardApiException.conflict("WORKSPACE_STORAGE_QUOTA_EXCEEDED",
                            "Workspace storage quota exceeded (" + usedBytes + " / " + quotaBytes + " bytes used).");
                }

                UUID attachmentId = UUID.randomUUID();
                String objectKey = buildObjectKey(context.workspaceId(), taskId, attachmentId);
                Instant expiresAt = now.plusSeconds(storageProperties.getPresignTtlSeconds());
                TaskAttachmentEntity entity = new TaskAttachmentEntity(
                        attachmentId,
                        taskId,
                        context.workspaceId(),
                        objectKey,
                        metadata.sanitizedFilename(),
                        metadata.contentType(),
                        metadata.byteSize(),
                        TaskAttachmentStatus.PENDING,
                        actorId,
                        expiresAt,
                        now);
                attachmentRepository.saveAndFlush(entity);
                return new ReservedAttachment(
                        attachmentId, taskId, context.workspaceId(), objectKey,
                        metadata.sanitizedFilename(), metadata.contentType(), metadata.byteSize());
            });

            ObjectStorageClient.PresignedUpload presigned;
            try {
                // Strictly outside any database transaction (T-050); presign staging key only.
                presigned = objectStorageClient.presignPut(
                        stagingObjectKey(reserved.objectKey()),
                        reserved.contentType(),
                        reserved.byteSize(),
                        storageProperties.presignTtl());
            } catch (ObjectStorageException exception) {
                releaseFailedReservation(reserved.attachmentId(), reserved.taskId());
                metrics.recordAttachment("presign", "unavailable");
                log.warn("Attachment presign failed due to storage outage correlationId={} workspaceId={} taskId={} "
                                + "attachmentId={} byteSize={} outcome=unavailable exceptionType={}",
                        BoardRequestContext.correlationId(), reserved.workspaceId(), taskId,
                        reserved.attachmentId(), reserved.byteSize(), exception.getClass().getSimpleName());
                throw storageUnavailable();
            }

            metrics.recordAttachment("presign", "success");
            log.info("Attachment upload presigned correlationId={} workspaceId={} taskId={} attachmentId={} "
                            + "byteSize={} outcome=success",
                    BoardRequestContext.correlationId(), reserved.workspaceId(), taskId,
                    reserved.attachmentId(), reserved.byteSize());
            return new PresignTaskAttachmentResponse(
                    reserved.attachmentId(),
                    presigned.url(),
                    presigned.expiresAt(),
                    presigned.requiredHeaders(),
                    reserved.sanitizedFilename(),
                    reserved.contentType(),
                    reserved.byteSize());
        } catch (BoardApiException exception) {
            if ("STORAGE_UNAVAILABLE".equals(exception.code())) {
                if (!storageProperties.isEnabled()) {
                    metrics.recordAttachment("presign", "unavailable");
                }
            } else {
                metrics.recordAttachment("presign",
                        "RATE_LIMIT_EXCEEDED".equals(exception.code()) ? "rate_limited" : "rejected");
            }
            throw exception;
        }
    }

    public TaskAttachmentResponse confirmUpload(UUID taskId, ConfirmTaskAttachmentRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkMutation(actorId);
            if (request == null || request.attachmentId() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "attachmentId is required.");
            }
            UUID attachmentId = request.attachmentId();

            PendingSnapshot snapshot = readTx.execute(status -> {
                TaskContext context = loadAccessibleWritableTask(taskId, actorId);
                TaskAttachmentEntity attachment = attachmentRepository.findByIdAndTaskId(attachmentId, taskId)
                        .orElseThrow(BoardApiException::notFound);
                if (attachment.getStatus() == TaskAttachmentStatus.READY) {
                    throw BoardApiException.conflict("ATTACHMENT_ALREADY_CONFIRMED",
                            "This attachment has already been confirmed.");
                }
                Instant now = clock.instant();
                boolean expired = attachment.getExpiresAt() == null || !attachment.getExpiresAt().isAfter(now);
                return new PendingSnapshot(
                        attachment.getId(),
                        context.taskId(),
                        context.boardId(),
                        context.columnId(),
                        context.workspaceId(),
                        attachment.getObjectKey(),
                        attachment.getOriginalFilename(),
                        attachment.getContentType(),
                        attachment.getByteSize(),
                        attachment.getExpiresAt(),
                        expired);
            });

            if (snapshot.expired()) {
                discardPendingAndQueueObjectDeletion(snapshot.attachmentId(), taskId, false);
                throw BoardApiException.conflict("UPLOAD_EXPIRED",
                        "The upload reservation has expired. Request a new upload URL and try again.");
            }

            String stagingKey = stagingObjectKey(snapshot.objectKey());
            ObjectStorageClient.ObjectHeaderRead headerRead;
            try {
                // Strictly outside any database transaction (T-050).
                headerRead = objectStorageClient.headAndReadHeader(
                        stagingKey, AttachmentContentValidator.HEADER_INSPECTION_BYTES);
            } catch (ObjectNotFoundException exception) {
                throw BoardApiException.badRequest("UPLOAD_NOT_FOUND",
                        "The file has not been uploaded to storage yet.");
            } catch (ObjectPreconditionFailedException exception) {
                throw BoardApiException.conflict("UPLOAD_CONFLICT",
                        "The uploaded file changed during verification. Upload again and retry.");
            } catch (ObjectStorageException exception) {
                metrics.recordAttachment("confirm", "unavailable");
                log.warn("Attachment confirmation failed due to storage outage correlationId={} workspaceId={} "
                                + "taskId={} attachmentId={} byteSize={} outcome=unavailable exceptionType={}",
                        BoardRequestContext.correlationId(), snapshot.workspaceId(), taskId,
                        snapshot.attachmentId(), snapshot.byteSize(), exception.getClass().getSimpleName());
                throw storageUnavailable();
            }

            try {
                contentValidator.validateUploadedBytes(
                        snapshot.contentType(),
                        headerRead.headerBytes(),
                        headerRead.contentLength(),
                        snapshot.byteSize(),
                        storageProperties.getMaxFileBytes());
            } catch (BoardApiException validationError) {
                discardPendingAndQueueObjectDeletion(snapshot.attachmentId(), taskId, true);
                log.warn("Rejected uploaded attachment content correlationId={} workspaceId={} taskId={} "
                                + "attachmentId={} byteSize={} outcome=rejected code={}",
                        BoardRequestContext.correlationId(), snapshot.workspaceId(), taskId,
                        snapshot.attachmentId(), headerRead.contentLength(), validationError.code());
                throw validationError;
            }

            try {
                // Promote validated bytes to immutable permanent key with CopySourceIfMatch (strictly outside DB TX).
                objectStorageClient.copyObject(
                        stagingKey, snapshot.objectKey(), headerRead.eTag(), snapshot.contentType());
            } catch (ObjectPreconditionFailedException exception) {
                throw BoardApiException.conflict("UPLOAD_CONFLICT",
                        "The uploaded file changed during verification. Upload again and retry.");
            } catch (ObjectNotFoundException exception) {
                throw BoardApiException.badRequest("UPLOAD_NOT_FOUND",
                        "The file has not been uploaded to storage yet.");
            } catch (ObjectStorageException exception) {
                metrics.recordAttachment("confirm", "unavailable");
                log.warn("Attachment promotion copy failed due to storage outage correlationId={} workspaceId={} "
                                + "taskId={} attachmentId={} byteSize={} outcome=unavailable exceptionType={}",
                        BoardRequestContext.correlationId(), snapshot.workspaceId(), taskId,
                        snapshot.attachmentId(), snapshot.byteSize(), exception.getClass().getSimpleName());
                throw storageUnavailable();
            }

            ConfirmOutcome outcome;
            try {
                outcome = writeTx.execute(status -> {
                    TaskContext context = lockAccessibleWritableTask(taskId, actorId);
                    TaskAttachmentEntity attachment = attachmentRepository
                            .findByIdAndTaskIdForUpdate(attachmentId, taskId)
                            .orElse(null);
                    if (attachment == null) {
                        deletionWorker.enqueueObject(snapshot.objectKey(), snapshot.workspaceId());
                        return ConfirmOutcome.notFound();
                    }
                    if (attachment.getStatus() == TaskAttachmentStatus.READY) {
                        // Never touch the permanent key of an already-committed READY attachment.
                        return ConfirmOutcome.alreadyConfirmed();
                    }
                    Instant now = clock.instant();
                    if (attachment.getExpiresAt() == null || !attachment.getExpiresAt().isAfter(now)) {
                        if (attachmentRepository.deleteIfPending(attachment.getId()) == 1) {
                            deletionWorker.enqueueObject(stagingKey, attachment.getWorkspaceId(), now);
                            // Another confirm that gave up may still be copying.
                            deletionWorker.enqueueObject(attachment.getObjectKey(), attachment.getWorkspaceId(),
                                    now.plus(AttachmentDeletionWorker.LATE_COPY_GRACE));
                        }
                        return ConfirmOutcome.expired();
                    }

                    Instant delayedStagingCleanup = attachment.getExpiresAt()
                            .plus(AttachmentDeletionWorker.STAGING_CLEANUP_GRACE);
                    attachment.markReady();
                    attachmentRepository.saveAndFlush(attachment);
                    // Clean up staging key after presign TTL expires so even a late post-confirm PUT is swept.
                    deletionWorker.enqueueObject(stagingKey, attachment.getWorkspaceId(), delayedStagingCleanup);
                    auditService.record(actorId, "UPDATE", "TASK", taskId, context.workspaceId(),
                            List.of("attachments"));
                    realtimePublisher.publish(context.boardId(), BoardMutationType.CARD_ATTACHMENTS_CHANGED,
                            new BoardMutationData(taskId, context.columnId(), null, null, null, null,
                                    List.of(context.columnId()), List.of("attachments"),
                                    List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                            actorId);
                    return ConfirmOutcome.confirmed(toResponse(attachment));
                });
            } catch (RuntimeException exception) {
                // If DB commit failed (e.g. board/task concurrently archived), clean up copied permanent object
                // ONLY if the attachment row is not READY.
                compensateCopiedPermanentObjectIfNotReady(
                        snapshot.attachmentId(), taskId, snapshot.objectKey(), snapshot.workspaceId());
                throw exception;
            }

            if (outcome == null || outcome.state() == ConfirmState.NOT_FOUND) {
                throw BoardApiException.notFound();
            }
            if (outcome.state() == ConfirmState.ALREADY_CONFIRMED) {
                throw BoardApiException.conflict("ATTACHMENT_ALREADY_CONFIRMED",
                        "This attachment has already been confirmed.");
            }
            if (outcome.state() == ConfirmState.EXPIRED) {
                throw BoardApiException.conflict("UPLOAD_EXPIRED",
                        "The upload reservation has expired. Request a new upload URL and try again.");
            }

            metrics.recordAttachment("confirm", "success");
            log.info("Attachment confirmed correlationId={} workspaceId={} taskId={} attachmentId={} "
                            + "byteSize={} outcome=success",
                    BoardRequestContext.correlationId(), snapshot.workspaceId(), taskId,
                    snapshot.attachmentId(), snapshot.byteSize());
            return outcome.response();
        } catch (BoardApiException exception) {
            if (!"STORAGE_UNAVAILABLE".equals(exception.code())) {
                metrics.recordAttachment("confirm",
                        "RATE_LIMIT_EXCEEDED".equals(exception.code()) ? "rate_limited" : "rejected");
            }
            throw exception;
        }
    }

    public TaskAttachmentListResponse listAttachments(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        return readTx.execute(status -> {
            TaskContext context = loadAccessibleReadableTask(taskId, actorId);
            List<TaskAttachmentResponse> items = attachmentRepository
                    .findAllByTaskIdAndStatusOrderByCreatedAtAscIdAsc(taskId, TaskAttachmentStatus.READY)
                    .stream()
                    .map(this::toResponse)
                    .toList();
            long usedBytes = attachmentRepository.sumActiveBytesForWorkspace(context.workspaceId(), clock.instant());
            return new TaskAttachmentListResponse(
                    items,
                    usedBytes,
                    storageProperties.getWorkspaceQuotaBytes(),
                    storageProperties.getMaxFileBytes(),
                    storageProperties.getMaxAttachmentsPerTask());
        });
    }

    public TaskAttachmentDownloadResponse getDownloadUrl(UUID attachmentId, boolean inlineRequested) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkDownload(actorId);
            DownloadSnapshot snapshot = readTx.execute(status -> {
                TaskAttachmentEntity attachment = attachmentRepository
                        .findByIdAndStatus(attachmentId, TaskAttachmentStatus.READY)
                        .orElseThrow(BoardApiException::notFound);
                loadAccessibleReadableTask(attachment.getTaskId(), actorId);
                return new DownloadSnapshot(
                        attachment.getId(),
                        attachment.getWorkspaceId(),
                        attachment.getTaskId(),
                        attachment.getObjectKey(),
                        attachment.getOriginalFilename(),
                        attachment.getContentType(),
                        attachment.getByteSize());
            });

            String contentDisposition = contentValidator.buildContentDisposition(
                    snapshot.filename(), snapshot.contentType(), inlineRequested);
            ObjectStorageClient.PresignedDownload presigned;
            try {
                // Strictly outside any database transaction (T-050).
                presigned = objectStorageClient.presignGet(
                        snapshot.objectKey(),
                        snapshot.contentType(),
                        contentDisposition,
                        storageProperties.presignTtl());
            } catch (ObjectStorageException exception) {
                metrics.recordAttachment("download", "unavailable");
                log.warn("Attachment download presign failed correlationId={} workspaceId={} taskId={} "
                                + "attachmentId={} outcome=unavailable exceptionType={}",
                        BoardRequestContext.correlationId(), snapshot.workspaceId(), snapshot.taskId(),
                        snapshot.attachmentId(), exception.getClass().getSimpleName());
                throw storageUnavailable();
            }

            metrics.recordAttachment("download", "success");
            return new TaskAttachmentDownloadResponse(
                    snapshot.attachmentId(),
                    presigned.url(),
                    presigned.expiresAt(),
                    snapshot.contentType(),
                    snapshot.filename(),
                    snapshot.byteSize());
        } catch (BoardApiException exception) {
            if (!"STORAGE_UNAVAILABLE".equals(exception.code())) {
                metrics.recordAttachment("download",
                        "RATE_LIMIT_EXCEEDED".equals(exception.code()) ? "rate_limited" : "rejected");
            }
            throw exception;
        }
    }

    public void deleteAttachment(UUID attachmentId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkMutation(actorId);
            DeletedSnapshot deleted = writeTx.execute(status -> {
                TaskAttachmentEntity initial = attachmentRepository.findById(attachmentId)
                        .orElseThrow(BoardApiException::notFound);
                TaskContext context = lockAccessibleWritableTask(initial.getTaskId(), actorId);
                TaskAttachmentEntity attachment = attachmentRepository
                        .findByIdAndTaskIdForUpdate(attachmentId, context.taskId())
                        .filter(row -> row.getStatus() == TaskAttachmentStatus.READY)
                        .orElseThrow(BoardApiException::notFound);

                deletionWorker.enqueueObject(attachment.getObjectKey(), attachment.getWorkspaceId());
                attachmentRepository.delete(attachment);
                attachmentRepository.flush();
                auditService.record(actorId, "UPDATE", "TASK", context.taskId(), context.workspaceId(),
                        List.of("attachments"));
                realtimePublisher.publish(context.boardId(), BoardMutationType.CARD_ATTACHMENTS_CHANGED,
                        new BoardMutationData(context.taskId(), context.columnId(), null, null, null, null,
                                List.of(context.columnId()), List.of("attachments"),
                                List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)),
                        actorId);
                return new DeletedSnapshot(context.workspaceId(), context.taskId(), attachment.getByteSize());
            });

            metrics.recordAttachment("delete", "success");
            log.info("Attachment deleted correlationId={} workspaceId={} taskId={} attachmentId={} "
                            + "byteSize={} outcome=success",
                    BoardRequestContext.correlationId(), deleted.workspaceId(), deleted.taskId(),
                    attachmentId, deleted.byteSize());
        } catch (BoardApiException exception) {
            metrics.recordAttachment("delete",
                    "RATE_LIMIT_EXCEEDED".equals(exception.code()) ? "rate_limited" : "rejected");
            throw exception;
        }
    }

    private void releaseFailedReservation(UUID attachmentId, UUID taskId) {
        try {
            writeTx.executeWithoutResult(status -> attachmentRepository
                    .findByIdAndTaskIdForUpdate(attachmentId, taskId)
                    .filter(row -> row.getStatus() == TaskAttachmentStatus.PENDING)
                    .ifPresent(row -> attachmentRepository.deleteIfPending(row.getId())));
        } catch (RuntimeException exception) {
            log.warn("Could not clean up failed presign reservation attachmentId={} exceptionType={}",
                    attachmentId, exception.getClass().getSimpleName());
        }
    }

    /**
     * Guards against deleting a concurrently confirmed {@code READY} attachment: acquires a row write lock,
     * re-verifies {@code status == PENDING}, deletes conditionally via {@code deleteIfPending}, and ONLY then
     * enqueues {@code staging/<objectKey>} for deletion. The permanent key follows later, because an earlier confirm
     * may have copied the file, or may still be copying it, without being able to commit or clean up.
     */
    void discardPendingAndQueueObjectDeletion(UUID attachmentId, UUID taskId, boolean scheduleDelayedSweep) {
        writeTx.executeWithoutResult(status -> attachmentRepository
                .findByIdAndTaskIdForUpdate(attachmentId, taskId)
                .filter(row -> row.getStatus() == TaskAttachmentStatus.PENDING)
                .ifPresent(row -> {
                    Instant now = clock.instant();
                    String stagingKey = stagingObjectKey(row.getObjectKey());
                    Instant expiresAt = row.getExpiresAt();
                    if (attachmentRepository.deleteIfPending(row.getId()) == 1) {
                        deletionWorker.enqueueObject(stagingKey, row.getWorkspaceId(), now);
                        deletionWorker.enqueueObject(row.getObjectKey(), row.getWorkspaceId(),
                                now.plus(AttachmentDeletionWorker.LATE_COPY_GRACE));
                        if (scheduleDelayedSweep && expiresAt != null && expiresAt.isAfter(now)) {
                            deletionWorker.enqueueObject(
                                    stagingKey,
                                    row.getWorkspaceId(),
                                    expiresAt.plus(AttachmentDeletionWorker.STAGING_CLEANUP_GRACE));
                        }
                    }
                }));
    }

    void compensateCopiedPermanentObjectIfNotReady(
            UUID attachmentId, UUID taskId, String permanentObjectKey, UUID workspaceId) {
        try {
            writeTx.executeWithoutResult(status -> {
                var row = attachmentRepository.findByIdAndTaskIdForUpdate(attachmentId, taskId);
                if (row.isEmpty()) {
                    deletionWorker.enqueueObject(permanentObjectKey, workspaceId);
                    return;
                }
                TaskAttachmentEntity entity = row.get();
                if (entity.getStatus() == TaskAttachmentStatus.READY) {
                    return;
                }
                if (entity.getStatus() == TaskAttachmentStatus.PENDING
                        && attachmentRepository.deleteIfPending(entity.getId()) == 1) {
                    Instant now = clock.instant();
                    deletionWorker.enqueueObject(permanentObjectKey, workspaceId,
                            now.plus(AttachmentDeletionWorker.LATE_COPY_GRACE));
                    String stagingKey = stagingObjectKey(entity.getObjectKey());
                    Instant expiresAt = entity.getExpiresAt();
                    Instant stagingNextAttempt = expiresAt != null && expiresAt.isAfter(now)
                            ? expiresAt.plus(AttachmentDeletionWorker.STAGING_CLEANUP_GRACE)
                            : now;
                    deletionWorker.enqueueObject(stagingKey, entity.getWorkspaceId(), stagingNextAttempt);
                }
            });
        } catch (RuntimeException exception) {
            log.warn("Could not schedule compensation cleanup for copied object attachmentId={} exceptionType={}",
                    attachmentId, exception.getClass().getSimpleName());
        }
    }

    private TaskContext lockWorkspaceAndWritableTask(UUID taskId, UUID actorId) {
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        workspaceAttachmentLock.lock(workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        TaskManagementService.requireActiveTask(task);
        return new TaskContext(task.getId(), board.getId(), task.getColumn().getId(), board.getWorkspaceId());
    }

    private TaskContext lockAccessibleWritableTask(UUID taskId, UUID actorId) {
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        TaskManagementService.requireActiveTask(task);
        return new TaskContext(task.getId(), board.getId(), task.getColumn().getId(), board.getWorkspaceId());
    }

    private TaskContext loadAccessibleWritableTask(UUID taskId, UUID actorId) {
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = task.getColumn().getBoard();
        requireMember(actorId, board.getWorkspaceId());
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
        TaskManagementService.requireActiveTask(task);
        return new TaskContext(task.getId(), board.getId(), task.getColumn().getId(), board.getWorkspaceId());
    }

    private TaskContext loadAccessibleReadableTask(UUID taskId, UUID actorId) {
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = task.getColumn().getBoard();
        requireMember(actorId, board.getWorkspaceId());
        return new TaskContext(task.getId(), board.getId(), task.getColumn().getId(), board.getWorkspaceId());
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private TaskAttachmentResponse toResponse(TaskAttachmentEntity entity) {
        return new TaskAttachmentResponse(
                entity.getId(),
                entity.getTaskId(),
                entity.getOriginalFilename(),
                entity.getContentType(),
                entity.getByteSize(),
                entity.getUploaderId(),
                entity.getCreatedAt(),
                contentValidator.isSafeRasterImage(entity.getContentType()));
    }

    static String buildObjectKey(UUID workspaceId, UUID taskId, UUID attachmentId) {
        return "workspaces/" + workspaceId + "/tasks/" + taskId + "/" + attachmentId;
    }

    static String stagingObjectKey(String permanentObjectKey) {
        return STAGING_PREFIX + permanentObjectKey;
    }

    private static BoardApiException storageUnavailable() {
        return BoardApiException.serviceUnavailable("STORAGE_UNAVAILABLE",
                "File storage is temporarily unavailable. Please try again later.");
    }

    private enum ConfirmState {
        CONFIRMED,
        NOT_FOUND,
        ALREADY_CONFIRMED,
        EXPIRED
    }

    private record ConfirmOutcome(ConfirmState state, TaskAttachmentResponse response) {
        private static ConfirmOutcome confirmed(TaskAttachmentResponse response) {
            return new ConfirmOutcome(ConfirmState.CONFIRMED, response);
        }

        private static ConfirmOutcome notFound() {
            return new ConfirmOutcome(ConfirmState.NOT_FOUND, null);
        }

        private static ConfirmOutcome alreadyConfirmed() {
            return new ConfirmOutcome(ConfirmState.ALREADY_CONFIRMED, null);
        }

        private static ConfirmOutcome expired() {
            return new ConfirmOutcome(ConfirmState.EXPIRED, null);
        }
    }

    private record TaskContext(UUID taskId, UUID boardId, UUID columnId, UUID workspaceId) {
    }

    private record ReservedAttachment(
            UUID attachmentId,
            UUID taskId,
            UUID workspaceId,
            String objectKey,
            String sanitizedFilename,
            String contentType,
            long byteSize) {
    }

    private record PendingSnapshot(
            UUID attachmentId,
            UUID taskId,
            UUID boardId,
            UUID columnId,
            UUID workspaceId,
            String objectKey,
            String filename,
            String contentType,
            long byteSize,
            Instant expiresAt,
            boolean expired) {
    }

    private record DownloadSnapshot(
            UUID attachmentId,
            UUID workspaceId,
            UUID taskId,
            String objectKey,
            String filename,
            String contentType,
            long byteSize) {
    }

    private record DeletedSnapshot(UUID workspaceId, UUID taskId, long byteSize) {
    }
}
