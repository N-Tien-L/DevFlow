package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.devflow.board.internal.entity.AccountCleanupJobEntity;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.board.internal.entity.AutomationActionType;
import io.devflow.board.internal.entity.BoardAutomationRuleEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.repository.AccountCleanupJobRepository;
import io.devflow.board.internal.repository.BoardAuditRepository;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardAutomationRuleRepository;
import io.devflow.board.internal.repository.BoardCustomFieldRepository;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardFilterPresetRepository;
import io.devflow.board.internal.repository.BoardPlanReceiptRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.BoardTaskTemplateRepository;
import io.devflow.board.internal.repository.CommentMentionRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskAssigneeRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.devflow.board.internal.repository.TaskCustomFieldValueRepository;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import io.devflow.common.event.DeletedUser;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs Board's account-deletion cleanup jobs (T-009) and retries the ones that failed.
 *
 * <p>A job is claimed with {@code FOR UPDATE SKIP LOCKED}, so the immediate after-commit attempt and the
 * scheduled retry (on any instance) never run it twice at once. The cleanup takes the deleted user's
 * {@link UserWriteLock} exclusively first, so it also covers Board writes that were already past their membership
 * check. The job row is deleted in the cleanup's own transaction: no row, no work left. A failure is recorded on
 * the row and retried with exponential backoff (30 s doubling, capped at 1 h) until it succeeds.
 *
 * <p>Metrics: {@code devflow.board.account_cleanup{kind,result=success|failed}} and the gauge
 * {@code devflow.board.account_cleanup.pending} (jobs not yet done).
 */
@Component
public class AccountCleanupProcessor {

    static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
    static final Duration MAX_RETRY_DELAY = Duration.ofHours(1);
    private static final int RETRY_BATCH = 50;

    private static final Logger log = LoggerFactory.getLogger(AccountCleanupProcessor.class);

    private final AccountCleanupJobRepository jobRepository;
    private final TaskRepository taskRepository;
    private final TaskAssigneeRepository taskAssigneeRepository;
    private final CommentRepository commentRepository;
    private final CommentMentionRepository mentionRepository;
    private final TaskCommentReactionRepository commentReactionRepository;
    private final TaskLinkRepository taskLinkRepository;
    private final BoardAuditRepository auditRepository;
    private final BoardCustomFieldRepository customFieldRepository;
    private final BoardFilterPresetRepository filterPresetRepository;
    private final BoardRepository boardRepository;
    private final BoardDraftSaveReceiptRepository draftSaveReceiptRepository;
    private final BoardPlanReceiptRepository planReceiptRepository;
    private final TaskChecklistItemRepository checklistItemRepository;
    private final TaskCustomFieldValueRepository customFieldValueRepository;
    private final TaskWatcherRepository watcherRepository;
    private final TaskAttachmentRepository attachmentRepository;
    private final SprintRepository sprintRepository;
    private final TaskStatusTransitionRepository transitionRepository;
    private final BoardAutomationRuleRepository automationRuleRepository;
    private final BoardAutomationExecutionRepository automationExecutionRepository;
    private final BoardTaskTemplateRepository taskTemplateRepository;
    private final BoardRecurringTaskRepository recurringTaskRepository;
    private final BoardRecurringTaskRunRepository recurringTaskRunRepository;
    private final AttachmentDeletionWorker attachmentDeletionWorker;
    private final WorkspaceAttachmentLock workspaceAttachmentLock;
    private final UserWriteLock userWriteLock;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private volatile Boolean taskKeyCounterTablePresent;
    private final AtomicLong pending = new AtomicLong();
    private volatile boolean gaugeRegistered;

    public AccountCleanupProcessor(
            AccountCleanupJobRepository jobRepository,
            TaskRepository taskRepository,
            TaskAssigneeRepository taskAssigneeRepository,
            CommentRepository commentRepository,
            CommentMentionRepository mentionRepository,
            TaskCommentReactionRepository commentReactionRepository,
            TaskLinkRepository taskLinkRepository,
            BoardAuditRepository auditRepository,
            BoardCustomFieldRepository customFieldRepository,
            BoardFilterPresetRepository filterPresetRepository,
            BoardRepository boardRepository,
            BoardDraftSaveReceiptRepository draftSaveReceiptRepository,
            BoardPlanReceiptRepository planReceiptRepository,
            TaskChecklistItemRepository checklistItemRepository,
            TaskCustomFieldValueRepository customFieldValueRepository,
            TaskWatcherRepository watcherRepository,
            TaskAttachmentRepository attachmentRepository,
            SprintRepository sprintRepository,
            TaskStatusTransitionRepository transitionRepository,
            BoardAutomationRuleRepository automationRuleRepository,
            BoardAutomationExecutionRepository automationExecutionRepository,
            BoardTaskTemplateRepository taskTemplateRepository,
            BoardRecurringTaskRepository recurringTaskRepository,
            BoardRecurringTaskRunRepository recurringTaskRunRepository,
            AttachmentDeletionWorker attachmentDeletionWorker,
            WorkspaceAttachmentLock workspaceAttachmentLock,
            UserWriteLock userWriteLock,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<JdbcTemplate> jdbcProvider) {
        this.jobRepository = jobRepository;
        this.taskRepository = taskRepository;
        this.taskAssigneeRepository = taskAssigneeRepository;
        this.commentRepository = commentRepository;
        this.mentionRepository = mentionRepository;
        this.commentReactionRepository = commentReactionRepository;
        this.taskLinkRepository = taskLinkRepository;
        this.auditRepository = auditRepository;
        this.customFieldRepository = customFieldRepository;
        this.filterPresetRepository = filterPresetRepository;
        this.boardRepository = boardRepository;
        this.draftSaveReceiptRepository = draftSaveReceiptRepository;
        this.planReceiptRepository = planReceiptRepository;
        this.checklistItemRepository = checklistItemRepository;
        this.customFieldValueRepository = customFieldValueRepository;
        this.watcherRepository = watcherRepository;
        this.attachmentRepository = attachmentRepository;
        this.sprintRepository = sprintRepository;
        this.transitionRepository = transitionRepository;
        this.automationRuleRepository = automationRuleRepository;
        this.automationExecutionRepository = automationExecutionRepository;
        this.taskTemplateRepository = taskTemplateRepository;
        this.recurringTaskRepository = recurringTaskRepository;
        this.recurringTaskRunRepository = recurringTaskRunRepository;
        this.attachmentDeletionWorker = attachmentDeletionWorker;
        this.workspaceAttachmentLock = workspaceAttachmentLock;
        this.userWriteLock = userWriteLock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.objectMapper = objectMapper;
        this.meterRegistryProvider = meterRegistryProvider;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.jdbc = jdbcProvider == null ? null : jdbcProvider.getIfAvailable();
    }

    /**
     * Records a job in the caller's transaction (Auth's deletion), so it commits or rolls back with the deletion.
     * Re-delivery of the same event is a no-op.
     */
    public void enqueue(AccountCleanupKind kind, UUID subjectId, UUID lockUserId) {
        if (jobRepository.findByKindAndSubjectId(kind, subjectId).isEmpty()) {
            jobRepository.save(new AccountCleanupJobEntity(kind, subjectId, lockUserId, clock.instant()));
        }
    }

    /**
     * Runs the job for this subject now, if there still is one. Never throws: a failure is recorded for retry.
     */
    public void runNow(AccountCleanupKind kind, UUID subjectId) {
        Optional<UUID> jobId;
        try {
            jobId = jobRepository.findByKindAndSubjectId(kind, subjectId).map(AccountCleanupJobEntity::getId);
        } catch (RuntimeException e) {
            log.error("Could not load {} cleanup job: {}; the scheduled retry will pick it up",
                    kind, e.getClass().getSimpleName());
            return;
        }
        jobId.ifPresent(this::run);
    }

    /**
     * Retries every job that is due, oldest first.
     */
    @Scheduled(initialDelayString = "${devflow.board.account-cleanup.retry-delay:PT1M}",
            fixedDelayString = "${devflow.board.account-cleanup.retry-delay:PT1M}")
    public void retryDue() {
        try {
            List<UUID> due = jobRepository.findDueIds(clock.instant(), PageRequest.of(0, RETRY_BATCH));
            due.forEach(this::run);
            updatePending();
        } catch (RuntimeException e) {
            log.error("Account cleanup retry pass failed: {}", e.getClass().getSimpleName());
        }
    }

    private void run(UUID jobId) {
        AccountCleanupKind[] kind = new AccountCleanupKind[1];
        try {
            String summary = transactionTemplate.execute(status -> {
                Optional<AccountCleanupJobEntity> claimed = jobRepository.claim(jobId);
                if (claimed.isEmpty()) {
                    return null; // done meanwhile, or being run elsewhere
                }
                AccountCleanupJobEntity job = claimed.get();
                kind[0] = job.getKind();
                userWriteLock.lockExclusive(job.getLockUserId());
                String result = cleanup(job.getKind(), job.getSubjectId());
                jobRepository.delete(job);
                return result;
            });
            if (summary != null) {
                count(kind[0], "success");
                log.info("Account deletion cleanup done for {}", summary);
            }
        } catch (RuntimeException e) {
            count(kind[0], "failed");
            recordFailure(jobId, e);
        }
        updatePending();
    }

    private String cleanup(AccountCleanupKind kind, UUID subject) {
        return switch (kind) {
            case USER -> {
                List<UUID> affectedTaskIds = taskAssigneeRepository.findTaskIdsByUserId(subject);
                taskAssigneeRepository.deleteByUserId(subject);
                int tasks = taskRepository.unassignUser(subject, clock.instant());
                if (!affectedTaskIds.isEmpty()) {
                    for (UUID affectedTaskId : affectedTaskIds) {
                        List<UUID> remaining = taskAssigneeRepository.findUserIdsByTaskId(affectedTaskId);
                        if (!remaining.isEmpty()) {
                            taskRepository.findById(affectedTaskId).ifPresent(t -> {
                                if (t.getAssigneeId() == null) {
                                    t.setAssigneeId(remaining.get(0));
                                }
                            });
                        }
                    }
                    taskRepository.flush();
                }
                int archives = taskRepository.scrubArchiveActor(subject);
                int comments = commentRepository.replaceAuthor(subject, DeletedUser.ID);
                int mentions = mentionRepository.deleteByUserId(subject);
                int commentReactions = commentReactionRepository.deleteByUserId(subject);
                int links = taskLinkRepository.anonymiseCreator(subject, DeletedUser.ID);
                int watchers = watcherRepository.deleteByUserId(subject);
                int checklistItems = checklistItemRepository.anonymiseCreator(subject, DeletedUser.ID);
                int attachments = attachmentRepository.replaceUploader(subject, DeletedUser.ID);
                int personalPresets = filterPresetRepository.deletePersonalPresetsByOwner(subject);
                int boardPresets = filterPresetRepository.anonymiseBoardPresetOwner(subject, DeletedUser.ID);
                int sprints = sprintRepository.anonymiseCreator(subject, DeletedUser.ID);
                int automationRules = automationRuleRepository.anonymiseCreator(subject, DeletedUser.ID);
                int scrubbedRuleConfigs = scrubAutomationRuleAssigneeReferences(subject);
                int taskTemplates = taskTemplateRepository.anonymiseCreator(subject, DeletedUser.ID);
                int recurringCreators = recurringTaskRepository.anonymiseCreator(subject, DeletedUser.ID);
                int recurringAssignees = recurringTaskRepository.unassignUser(subject);
                int customFields = customFieldRepository.anonymiseCreator(subject, DeletedUser.ID);
                int draftReceipts = draftSaveReceiptRepository.deleteByActorId(subject);
                int planReceipts = planReceiptRepository.deleteByActorId(subject);
                int audits = auditRepository.anonymiseActor(subject, DeletedUser.ID);
                yield "user " + subject + ": " + tasks + " tasks unassigned, " + comments
                        + " comments, " + mentions + " mentions, " + commentReactions
                        + " comment reactions, " + watchers + " watchers and "
                        + personalPresets + " personal filter presets cleared, "
                        + checklistItems + " checklist creators, " + links + " links, " + attachments
                        + " attachments, " + boardPresets + " board filter presets, " + sprints + " sprints, "
                        + automationRules + " automation rules, " + scrubbedRuleConfigs + " rule configs, "
                        + taskTemplates + " task templates, " + recurringCreators + " recurring creators, "
                        + recurringAssignees + " recurring assignees, "
                        + customFields + " custom fields, "
                        + draftReceipts + " draft receipts and " + planReceipts + " plan receipts deleted, "
                        + archives + " archive actors and " + audits + " audit rows anonymised";
            }
            case WORKSPACE -> eraseWorkspaceInCurrentTransaction(subject, false);
        };
    }

    /**
     * Synchronous Board cleanup joining Auth's explicit workspace deletion transaction (T-064).
     * Lock order: exclusive {@code 0x7064} (already held by Auth) -> {@link WorkspaceAttachmentLock} (Level 5)
     * -> {@code boards} ordered {@code id ASC} (Level 6) -> {@code board_audit_events} ordered {@code id ASC} (Level 7).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseWorkspaceSynchronously(UUID workspaceId) {
        String summary = eraseWorkspaceInCurrentTransaction(workspaceId, true);
        log.info("Synchronous Board workspace erasure done for {}", summary);
    }

    /**
     * Synchronous Board audit actor anonymization joining Auth's account-deletion transaction (T-064).
     * Lock order: {@link UserWriteLock} exclusive (Level 4) -> {@code board_audit_events} ordered {@code id ASC} (Level 7).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int anonymiseUserAuditSynchronously(UUID userId) {
        userWriteLock.lockExclusive(userId);
        return auditRepository.anonymiseActorOrdered(userId, DeletedUser.ID);
    }

    /** The user cleanup for a caller that keeps its own record of the work, as the split services do. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseUserSynchronously(UUID userId) {
        userWriteLock.lockExclusive(userId);
        log.info("Synchronous Board account cleanup done for {}", cleanup(AccountCleanupKind.USER, userId));
    }

    /** Queues some of the files of a deleted workspace. Returns zero when none is left for {@link #eraseBoardSynchronously}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int eraseFilesSynchronously(UUID workspaceId, int limit) {
        workspaceAttachmentLock.lock(workspaceId);
        return attachmentDeletionWorker.enqueueBatchForWorkspaceAndDeleteMetadata(workspaceId, limit);
    }

    /**
     * Deletes one board of a deleted workspace, so that a large workspace does not need one long transaction. Finish
     * with {@link #eraseWorkspaceSynchronously}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseBoardSynchronously(UUID workspaceId, UUID boardId) {
        workspaceAttachmentLock.lock(workspaceId);
        // Every Board write locks its board before anything in it.
        jdbc.queryForList("SELECT id FROM boards WHERE id = ? AND workspace_id = ? FOR UPDATE", boardId, workspaceId);
        // The files are found through rows that go with the board.
        attachmentDeletionWorker.enqueueForWorkspaceAndDeleteMetadata(workspaceId);
        deleteBoardRows(List.of(boardId));
        jdbc.update("DELETE FROM boards WHERE id = ? AND workspace_id = ?", boardId, workspaceId);
    }

    private String eraseWorkspaceInCurrentTransaction(UUID workspaceId, boolean deletePendingWorkspaceJobs) {
        workspaceAttachmentLock.lock(workspaceId);
        List<UUID> boardIds = boardRepository.findAllByWorkspaceIdOrderByIdAscForUpdate(workspaceId)
                .stream().map(BoardEntity::getId).toList();
        auditRepository.lockIdsByWorkspaceIdOrderByIdAsc(workspaceId);
        int attachments = attachmentDeletionWorker.enqueueForWorkspaceAndDeleteMetadata(workspaceId);
        int audits = auditRepository.deleteByWorkspaceId(workspaceId);
        if (deletePendingWorkspaceJobs) {
            jobRepository.deleteByKindAndSubjectId(AccountCleanupKind.WORKSPACE, workspaceId);
        }
        if (!boardIds.isEmpty()) {
            deleteBoardRows(boardIds);
        }
        draftSaveReceiptRepository.deleteByWorkspaceId(workspaceId);
        deleteTaskKeyCounter(workspaceId);
        int boards = boardRepository.deleteByWorkspaceId(workspaceId);
        return "workspace " + workspaceId + ": " + boards + " boards, " + attachments
                + " attachment outbox entries queued and " + audits + " audit rows deleted";
    }

    private void deleteBoardRows(List<UUID> boardIds) {
        filterPresetRepository.deleteByBoardIdIn(boardIds);
        taskLinkRepository.deleteByBoardIdIn(boardIds);
        commentReactionRepository.deleteByBoardIdIn(boardIds);
        recurringTaskRunRepository.deleteByBoardIdIn(boardIds);
        recurringTaskRepository.deleteByBoardIdIn(boardIds);
        automationExecutionRepository.deleteByBoardIdIn(boardIds);
        automationRuleRepository.deleteByBoardIdIn(boardIds);
        taskTemplateRepository.deleteByBoardIdIn(boardIds);
        customFieldValueRepository.deleteByBoardIdIn(boardIds);
        customFieldRepository.deleteByBoardIdIn(boardIds);
        transitionRepository.deleteByBoardIdIn(boardIds);
        sprintRepository.deleteByBoardIdIn(boardIds);
    }

    private void deleteTaskKeyCounter(UUID workspaceId) {
        if (jdbc == null || !hasTaskKeyCounterTable()) {
            return;
        }
        jdbc.update("DELETE FROM board_task_key_counters WHERE workspace_id = ?", workspaceId);
    }

    private boolean hasTaskKeyCounterTable() {
        Boolean present = taskKeyCounterTablePresent;
        if (present == null) {
            present = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
                var meta = connection.getMetaData();
                try (ResultSet lower = meta.getTables(null, null, "board_task_key_counters", null)) {
                    if (lower.next()) {
                        return true;
                    }
                }
                try (ResultSet upper = meta.getTables(null, null, "BOARD_TASK_KEY_COUNTERS", null)) {
                    return upper.next();
                }
            }));
            taskKeyCounterTablePresent = present;
        }
        return present;
    }

    private int scrubAutomationRuleAssigneeReferences(UUID deletedUserId) {
        String target = deletedUserId.toString();
        List<BoardAutomationRuleEntity> candidates = automationRuleRepository.findReferencingUserId(target);
        int updated = 0;
        for (BoardAutomationRuleEntity rule : candidates) {
            boolean changed = false;
            String cleanedTrigger = scrubAssigneeId(rule.getTriggerConfigJson(), target);
            if (cleanedTrigger != null) {
                rule.setTriggerConfigJson(cleanedTrigger);
                // Disable so scrubbing a user-scoped TASK_ASSIGNED trigger never widens it to wildcard.
                rule.setEnabled(false);
                changed = true;
            }
            String cleanedAction = scrubAssigneeId(rule.getActionConfigJson(), target);
            if (cleanedAction != null) {
                rule.setActionConfigJson(cleanedAction);
                if (rule.getActionType() == AutomationActionType.ASSIGN_USER) {
                    rule.setEnabled(false);
                }
                changed = true;
            }
            if (changed) {
                updated++;
            }
        }
        if (updated > 0) {
            automationRuleRepository.flush();
        }
        return updated;
    }

    private String scrubAssigneeId(String json, String deletedUserIdText) {
        if (json == null || !json.contains(deletedUserIdText)) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root instanceof ObjectNode obj && obj.has("assigneeId")) {
                JsonNode assigneeNode = obj.get("assigneeId");
                if (assigneeNode != null && assigneeNode.isTextual()
                        && deletedUserIdText.equalsIgnoreCase(assigneeNode.asText())) {
                    obj.putNull("assigneeId");
                    return objectMapper.writeValueAsString(obj);
                }
            }
            return null;
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private void recordFailure(UUID jobId, RuntimeException failure) {
        String errorType = failure.getClass().getSimpleName();
        try {
            Integer attempts = transactionTemplate.execute(status -> jobRepository.findById(jobId).map(job -> {
                job.recordFailure(clock.instant(), retryDelay(job.getAttempts() + 1), errorType);
                return job.getAttempts();
            }).orElse(null));
            // Exception text is not logged: it may echo SQL parameters.
            log.error("Account deletion cleanup job {} failed (attempt {}): {}; will retry",
                    jobId, attempts, errorType);
        } catch (RuntimeException e) {
            log.error("Account deletion cleanup job {} failed ({}) and the failure could not be recorded ({}); "
                    + "it stays due and is retried", jobId, errorType, e.getClass().getSimpleName());
        }
    }

    static Duration retryDelay(int attempts) {
        int doublings = Math.min(Math.max(attempts - 1, 0), 20);
        Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << doublings);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    private void count(AccountCleanupKind kind, String result) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter("devflow.board.account_cleanup",
                    "kind", kind == null ? "unknown" : kind.name().toLowerCase(Locale.ROOT), "result", result).increment();
        }
    }

    private void updatePending() {
        try {
            pending.set(jobRepository.count());
        } catch (RuntimeException e) {
            return;
        }
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null && !gaugeRegistered) {
            Gauge.builder("devflow.board.account_cleanup.pending", pending, AtomicLong::get)
                    .description("Board account-deletion cleanup jobs not yet done")
                    .register(registry);
            gaugeRegistered = true;
        }
    }
}
