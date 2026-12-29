package io.devflow.board.internal;

import io.devflow.board.internal.entity.AttachmentDeletionOutboxEntity;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import io.devflow.board.internal.repository.AttachmentDeletionOutboxRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.storage.ObjectStorageClient;
import io.devflow.board.internal.storage.StorageProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Durable GDPR cascade outbox and expired-reservation sweeper for task attachments (T-067).
 *
 * <p>Metadata enqueuing happens INSIDE the deleting database transaction so object keys are never lost.
 * Actual {@link ObjectStorageClient#deleteObject(String)} calls ALWAYS execute OUTSIDE any database
 * transaction using short claim/lease and completion transactions (T-050).
 */
@Component
public class AttachmentDeletionWorker {

    static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
    static final Duration MAX_RETRY_DELAY = Duration.ofHours(1);
    /**
     * Longer than the longest copy to a permanent key (three attempts of 7 s and their pauses). A copy that is still
     * running when its row goes would otherwise land after the deletion and stay for good.
     */
    static final Duration LATE_COPY_GRACE = Duration.ofSeconds(60);
    /** A confirm has this long to copy the file and commit. After that its copy is deleted. */
    static final Duration COPY_RESERVATION = LATE_COPY_GRACE.multipliedBy(2);
    static final Duration STAGING_CLEANUP_GRACE = Duration.ofSeconds(5);
    private static final Duration LEASE_DURATION = Duration.ofSeconds(60);
    private static final int OUTBOX_BATCH_SIZE = 25;
    private static final int MAX_BATCHES_PER_PASS = 20;
    private static final int EXPIRED_PENDING_BATCH_SIZE = 50;

    private static final Logger log = LoggerFactory.getLogger(AttachmentDeletionWorker.class);

    private final AttachmentDeletionOutboxRepository outboxRepository;
    private final TaskAttachmentRepository attachmentRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectStorageClient objectStorageClient;
    private final AttachmentCleanupExecutor cleanupExecutor;
    private final TaskAttachmentMetrics metrics;
    private final StorageProperties storageProperties;
    private final TransactionTemplate requiresNewTx;
    private final Clock clock;

    public AttachmentDeletionWorker(
            AttachmentDeletionOutboxRepository outboxRepository,
            TaskAttachmentRepository attachmentRepository,
            JdbcTemplate jdbcTemplate,
            ObjectStorageClient objectStorageClient,
            AttachmentCleanupExecutor cleanupExecutor,
            TaskAttachmentMetrics metrics,
            StorageProperties storageProperties,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider) {
        this.outboxRepository = outboxRepository;
        this.attachmentRepository = attachmentRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectStorageClient = objectStorageClient;
        this.cleanupExecutor = cleanupExecutor;
        this.metrics = metrics;
        this.storageProperties = storageProperties;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    /** Enqueues one object key for immediate deletion inside the caller's active transaction. */
    public void enqueueObject(String objectKey, UUID workspaceId) {
        enqueueObject(objectKey, workspaceId, clock.instant());
    }

    /** Enqueues one object key at the specified {@code nextAttemptAt} inside the caller's active transaction. */
    public void enqueueObject(String objectKey, UUID workspaceId, Instant nextAttemptAt) {
        Instant now = clock.instant();
        Instant dueAt = nextAttemptAt == null ? now : nextAttemptAt;
        outboxRepository.save(new AttachmentDeletionOutboxEntity(objectKey, workspaceId, now, dueAt));
        if (!dueAt.isAfter(now)) {
            registerAfterCommitDispatch();
        }
    }

    record CopyReservation(UUID outboxId, Instant dueAt) {
    }

    /** Schedules the deletion of a copy that is about to be made. Call {@link #keepCopy} to keep the copy. */
    CopyReservation reserveCopy(String objectKey, UUID workspaceId) {
        Instant now = clock.instant();
        // The database keeps microseconds, and keepCopy compares for equality.
        Instant dueAt = now.plus(COPY_RESERVATION).truncatedTo(ChronoUnit.MICROS);
        var entry = outboxRepository.save(new AttachmentDeletionOutboxEntity(objectKey, workspaceId, now, dueAt));
        return new CopyReservation(entry.getId(), dueAt);
    }

    /**
     * Cancels the deletion in the caller's transaction. Returns false when a worker has taken it: a claim moves
     * {@code next_attempt_at}, and from then on the object may be gone.
     */
    boolean keepCopy(CopyReservation reservation) {
        return outboxRepository.deleteUnclaimed(reservation.outboxId(), reservation.dueAt()) == 1;
    }

    /** Enqueues all attachments for a deleted task and removes their metadata rows in the caller's transaction. */
    public int enqueueForTaskAndDeleteMetadata(UUID taskId) {
        List<TaskAttachmentEntity> attachments = attachmentRepository.findAllByTaskId(taskId);
        if (attachments.isEmpty()) {
            return 0;
        }
        int enqueued = enqueueAttachmentEntities(attachments);
        attachmentRepository.deleteByTaskId(taskId);
        return enqueued;
    }

    /** Enqueues all attachments belonging to any task on a deleted board inside the caller's transaction. */
    public int enqueueForBoardAndDeleteMetadata(UUID boardId) {
        List<BoardAttachmentRef> refs = jdbcTemplate.query("""
                SELECT a.id, a.object_key, a.workspace_id, a.status, a.expires_at
                FROM task_attachments a
                JOIN tasks t ON t.id = a.task_id
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = ?
                """,
                (rs, rowNum) -> {
                    Timestamp expires = rs.getTimestamp("expires_at");
                    return new BoardAttachmentRef(
                            rs.getObject("id", UUID.class),
                            rs.getString("object_key"),
                            rs.getObject("workspace_id", UUID.class),
                            TaskAttachmentStatus.valueOf(rs.getString("status")),
                            expires == null ? null : expires.toInstant());
                },
                boardId);
        if (refs.isEmpty()) {
            return 0;
        }
        Instant now = clock.instant();
        List<AttachmentDeletionOutboxEntity> entries = new ArrayList<>(refs.size() * 2);
        List<UUID> ids = new ArrayList<>(refs.size());
        boolean hasImmediate = false;
        for (BoardAttachmentRef ref : refs) {
            ids.add(ref.id());
            for (AttachmentDeletionOutboxEntity outbox : toOutboxEntries(
                    ref.objectKey(), ref.workspaceId(), ref.status(), ref.expiresAt(), now)) {
                entries.add(outbox);
                if (!outbox.getNextAttemptAt().isAfter(now)) {
                    hasImmediate = true;
                }
            }
        }
        outboxRepository.saveAll(entries);
        outboxRepository.flush();
        attachmentRepository.deleteAllByIdInBatch(ids);
        attachmentRepository.flush();
        if (hasImmediate) {
            registerAfterCommitDispatch();
        }
        return entries.size();
    }

    /** Enqueues all attachments for a deleted workspace (GDPR cascade) in the caller's transaction. */
    public int enqueueForWorkspaceAndDeleteMetadata(UUID workspaceId) {
        List<TaskAttachmentEntity> attachments = attachmentRepository.findAllByWorkspaceId(workspaceId);
        if (attachments.isEmpty()) {
            return 0;
        }
        int enqueued = enqueueAttachmentEntities(attachments);
        attachmentRepository.deleteByWorkspaceId(workspaceId);
        return enqueued;
    }

    /** The same for at most {@code limit} files. Returns how many files it took, so zero means that none is left. */
    public int enqueueBatchForWorkspaceAndDeleteMetadata(UUID workspaceId, int limit) {
        List<TaskAttachmentEntity> attachments =
                attachmentRepository.findByWorkspaceIdOrderByIdAsc(workspaceId, PageRequest.of(0, limit));
        if (attachments.isEmpty()) {
            return 0;
        }
        enqueueAttachmentEntities(attachments);
        attachmentRepository.deleteByIdIn(attachments.stream().map(TaskAttachmentEntity::getId).toList());
        return attachments.size();
    }

    /** Submits an immediate non-blocking cleanup pass onto the bounded platform-thread executor. */
    public void triggerDispatch() {
        boolean accepted = cleanupExecutor.submit(this::processDue);
        if (!accepted) {
            log.warn("Attachment cleanup executor saturated; scheduled retry will drain pending deletions");
        }
    }

    @Scheduled(
            initialDelayString = "${devflow.storage.cleanup.retry-delay:PT1M}",
            fixedDelayString = "${devflow.storage.cleanup.retry-delay:PT1M}")
    public void scheduledProcessDue() {
        if (!storageProperties.getCleanup().isWorkerEnabled()) {
            return;
        }
        processDue();
    }

    @Scheduled(
            initialDelayString = "${devflow.storage.cleanup.pending-sweep-delay:PT2M}",
            fixedDelayString = "${devflow.storage.cleanup.pending-sweep-delay:PT2M}")
    public void scheduledSweepExpiredPending() {
        if (!storageProperties.getCleanup().isWorkerEnabled()) {
            return;
        }
        sweepExpiredPending();
    }

    /** Processes due outbox entries outside any DB transaction; returns number of successfully deleted objects. */
    public int processDue() {
        int deletedCount = 0;
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_PASS; batch++) {
                List<UUID> dueIds = requiresNewTx.execute(status ->
                        outboxRepository.findDueIds(clock.instant(), PageRequest.of(0, OUTBOX_BATCH_SIZE)));
                if (dueIds == null || dueIds.isEmpty()) {
                    break;
                }
                int progressedInBatch = 0;
                for (UUID outboxId : dueIds) {
                    if (processOne(outboxId)) {
                        deletedCount++;
                        progressedInBatch++;
                    }
                }
                if (progressedInBatch == 0) {
                    break;
                }
            }
            updatePendingGauge();
        } catch (RuntimeException exception) {
            log.error("Attachment deletion outbox pass failed; exceptionType={}",
                    exception.getClass().getSimpleName());
        }
        return deletedCount;
    }

    /**
     * Moves expired {@code PENDING} attachment reservations into the deletion outbox under
     * {@code FOR UPDATE SKIP LOCKED} so a concurrently confirmed {@code READY} attachment is never touched.
     */
    public int sweepExpiredPending() {
        Integer swept;
        try {
            swept = requiresNewTx.execute(status -> {
                Instant now = clock.instant();
                List<UUID> candidateIds = attachmentRepository.findExpiredPendingIds(
                        now, PageRequest.of(0, EXPIRED_PENDING_BATCH_SIZE));
                if (candidateIds.isEmpty()) {
                    return 0;
                }
                int count = 0;
                for (UUID candidateId : candidateIds) {
                    Optional<TaskAttachmentEntity> claimed = attachmentRepository.claimForSweep(candidateId);
                    if (claimed.isEmpty()) {
                        continue;
                    }
                    TaskAttachmentEntity pending = claimed.get();
                    if (pending.getStatus() != TaskAttachmentStatus.PENDING
                            || pending.getExpiresAt() == null
                            || pending.getExpiresAt().isAfter(now)) {
                        continue;
                    }
                    if (attachmentRepository.deleteIfPending(pending.getId()) == 1) {
                        // The row's own key too: a confirm of an older version may have copied the file there and then
                        // neither committed nor cleaned up. Deleting a missing object succeeds.
                        outboxRepository.saveAll(toOutboxEntries(pending.getObjectKey(), pending.getWorkspaceId(),
                                pending.getStatus(), pending.getExpiresAt(), now));
                        count++;
                    }
                }
                if (count > 0) {
                    outboxRepository.flush();
                }
                return count;
            });
        } catch (RuntimeException exception) {
            log.error("Expired pending attachment sweep failed; exceptionType={}",
                    exception.getClass().getSimpleName());
            return 0;
        }
        int count = swept == null ? 0 : swept;
        if (count > 0) {
            metrics.recordCleanup("swept");
            triggerDispatch();
        }
        return count;
    }

    private int enqueueAttachmentEntities(List<TaskAttachmentEntity> attachments) {
        Instant now = clock.instant();
        List<AttachmentDeletionOutboxEntity> entries = new ArrayList<>(attachments.size() * 2);
        boolean hasImmediate = false;
        for (TaskAttachmentEntity attachment : attachments) {
            List<AttachmentDeletionOutboxEntity> outboxItems = toOutboxEntries(
                    attachment.getObjectKey(),
                    attachment.getWorkspaceId(),
                    attachment.getStatus(),
                    attachment.getExpiresAt(),
                    now);
            for (AttachmentDeletionOutboxEntity outbox : outboxItems) {
                entries.add(outbox);
                if (!outbox.getNextAttemptAt().isAfter(now)) {
                    hasImmediate = true;
                }
            }
        }
        outboxRepository.saveAll(entries);
        outboxRepository.flush();
        if (hasImmediate) {
            registerAfterCommitDispatch();
        }
        return entries.size();
    }

    /**
     * Enqueues both {@code staging/<key>} and the row's own {@code <key>} for {@code PENDING} attachments (T-064).
     * Confirms used to copy to the row's key. Now each has a key of its own, see {@link #reserveCopy}.
     */
    private static List<AttachmentDeletionOutboxEntity> toOutboxEntries(
            String permanentKey,
            UUID workspaceId,
            TaskAttachmentStatus status,
            Instant expiresAt,
            Instant now) {
        if (status == TaskAttachmentStatus.PENDING) {
            String stagingKey = TaskAttachmentService.stagingObjectKey(permanentKey);
            Instant dueAt = expiresAt != null && expiresAt.isAfter(now)
                    ? expiresAt.plus(STAGING_CLEANUP_GRACE)
                    : now;
            return List.of(
                    new AttachmentDeletionOutboxEntity(stagingKey, workspaceId, now, dueAt),
                    new AttachmentDeletionOutboxEntity(permanentKey, workspaceId, now,
                            dueAt.isAfter(now.plus(LATE_COPY_GRACE)) ? dueAt : now.plus(LATE_COPY_GRACE)));
        }
        return List.of(new AttachmentDeletionOutboxEntity(permanentKey, workspaceId, now, now));
    }

    private boolean processOne(UUID outboxId) {
        Optional<ClaimedOutbox> claimed = claimAndLease(outboxId);
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedOutbox entry = claimed.get();
        try {
            // Strictly outside any database transaction (T-050).
            objectStorageClient.deleteObject(entry.objectKey());
        } catch (RuntimeException failure) {
            recordFailure(entry.id(), entry.workspaceId(), failure);
            metrics.recordCleanup("failed");
            return false;
        }
        completeDeletion(entry.id());
        metrics.recordCleanup("success");
        return true;
    }

    private Optional<ClaimedOutbox> claimAndLease(UUID outboxId) {
        Optional<ClaimedOutbox> result = requiresNewTx.execute(status -> {
            Optional<AttachmentDeletionOutboxEntity> locked = outboxRepository.claim(outboxId);
            if (locked.isEmpty()) {
                return Optional.empty();
            }
            AttachmentDeletionOutboxEntity entity = locked.get();
            Instant now = clock.instant();
            if (entity.getNextAttemptAt().isAfter(now)) {
                return Optional.empty();
            }
            entity.leaseUntil(now.plus(LEASE_DURATION));
            outboxRepository.flush();
            return Optional.of(new ClaimedOutbox(entity.getId(), entity.getObjectKey(), entity.getWorkspaceId()));
        });
        return result == null ? Optional.empty() : result;
    }

    private void completeDeletion(UUID outboxId) {
        requiresNewTx.executeWithoutResult(status -> outboxRepository.deleteByOutboxId(outboxId));
    }

    private void recordFailure(UUID outboxId, UUID workspaceId, RuntimeException failure) {
        String errorType = failure.getClass().getSimpleName();
        try {
            Integer attempts = requiresNewTx.execute(status -> outboxRepository.findById(outboxId).map(entity -> {
                Instant now = clock.instant();
                entity.recordFailure(now, retryDelay(entity.getAttempts() + 1), errorType);
                outboxRepository.flush();
                return entity.getAttempts();
            }).orElse(null));
            log.warn("Attachment object deletion failed outboxId={} workspaceId={} attempt={} exceptionType={}; will retry",
                    outboxId, workspaceId, attempts, errorType);
        } catch (RuntimeException exception) {
            log.error("Could not record attachment deletion failure outboxId={} exceptionType={}",
                    outboxId, exception.getClass().getSimpleName());
        }
    }

    private void updatePendingGauge() {
        try {
            Long count = requiresNewTx.execute(status -> outboxRepository.count());
            if (count != null) {
                metrics.updatePendingCleanup(count);
            }
        } catch (RuntimeException ignored) {
            // Metric refresh failure must not interrupt cleanup.
        }
    }

    private void registerAfterCommitDispatch() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    triggerDispatch();
                }
            });
        } else {
            triggerDispatch();
        }
    }

    static Duration retryDelay(int attempts) {
        int doublings = Math.min(Math.max(attempts - 1, 0), 20);
        Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << doublings);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    private record BoardAttachmentRef(
            UUID id, String objectKey, UUID workspaceId, TaskAttachmentStatus status, Instant expiresAt) {
    }

    private record ClaimedOutbox(UUID id, String objectKey, UUID workspaceId) {
    }
}
