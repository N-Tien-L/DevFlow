package io.devflow.board.internal;

import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskRunEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.common.event.DeletedUser;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Retry-safe, idempotent recurring task scheduler (T-075).
 *
 * <p>Each due schedule is claimed inside an isolated {@code REQUIRES_NEW} transaction (6s timeout)
 * via {@code FOR UPDATE SKIP LOCKED}, locks the owning Board, and writes a unique
 * {@code (recurring_task_id, scheduled_for)} receipt row into {@code board_recurring_task_runs}
 * BEFORE instantiating the task. Concurrent polls or retries for the same scheduled slot therefore
 * produce zero duplicate tasks.
 */
@Component
public class BoardRecurringTaskScheduler {

    private static final Logger log = LoggerFactory.getLogger(BoardRecurringTaskScheduler.class);
    private static final int BATCH_SIZE = 25;
    private static final int WRITE_TX_TIMEOUT_SECONDS = 6;

    private final BoardRecurringTaskRepository recurringRepository;
    private final BoardRecurringTaskRunRepository runRepository;
    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final BoardTaskTemplateService templateService;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAutomationMetrics metrics;
    private final EntityManager entityManager;
    private final TransactionTemplate requiresNewTx;
    private final Clock clock;
    private final boolean enabled;

    public BoardRecurringTaskScheduler(
            BoardRecurringTaskRepository recurringRepository,
            BoardRecurringTaskRunRepository runRepository,
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            BoardTaskTemplateService templateService,
            WorkspaceMembershipPermissionService permissionService,
            BoardAutomationMetrics metrics,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.recurring.enabled:true}") boolean enabled) {
        this.recurringRepository = recurringRepository;
        this.runRepository = runRepository;
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.templateService = templateService;
        this.permissionService = permissionService;
        this.metrics = metrics;
        this.entityManager = entityManager;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx.setTimeout(WRITE_TX_TIMEOUT_SECONDS);
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${devflow.board.recurring.poll-interval:PT1M}")
    public void pollDueSchedules() {
        if (!enabled) {
            return;
        }
        runDueNow();
    }

    /** Processes up to 25 due recurring task schedules as of the current clock instant. */
    public int runDueNow() {
        return runDueNow(clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    /** Deterministic entrypoint used by tests to process all due recurring schedules as of {@code referenceNow}. */
    public int runDueNow(Instant referenceNow) {
        Instant now = referenceNow.truncatedTo(ChronoUnit.MICROS);
        List<UUID> dueIds;
        try {
            dueIds = recurringRepository.findDueEnabledIds(now, PageRequest.of(0, BATCH_SIZE));
        } catch (RuntimeException exception) {
            log.error("Recurring task due-schedule query failed exceptionType={}",
                    exception.getClass().getSimpleName());
            return 0;
        }
        int created = 0;
        for (UUID scheduleId : dueIds) {
            if (executeDueSchedule(scheduleId, now)) {
                created++;
            }
        }
        return created;
    }

    /** Executes one due schedule safely inside its own bounded REQUIRES_NEW transaction. */
    public boolean executeDueSchedule(UUID scheduleId, Instant referenceNow) {
        Instant now = referenceNow.truncatedTo(ChronoUnit.MICROS);
        Instant[] claimedSlot = new Instant[1];
        try {
            Boolean created = requiresNewTx.execute(status -> {
                Optional<BoardRecurringTaskEntity> claimed = recurringRepository.claimForUpdate(scheduleId);
                if (claimed.isEmpty()) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }
                BoardRecurringTaskEntity schedule = claimed.get();
                if (!schedule.isEnabled() || schedule.getNextRunAt().isAfter(now)) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }
                BoardEntity board = boardRepository.findByIdForUpdate(schedule.getBoardId()).orElse(null);
                if (board == null) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }
                entityManager.refresh(board);
                if (board.isArchived()) {
                    metrics.recordRecurringRun("skipped_archived");
                    log.info("Skipped recurring schedule on archived board boardId={} scheduleId={}",
                            board.getId(), scheduleId);
                    return Boolean.FALSE;
                }
                ColumnEntity column = columnRepository
                        .findByIdAndBoard_Id(schedule.getColumnId(), board.getId())
                        .orElse(null);
                if (column == null) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }

                Instant scheduledFor = schedule.getNextRunAt().truncatedTo(ChronoUnit.MICROS);
                claimedSlot[0] = scheduledFor;

                // Persist unique receipt FIRST so any retry or race on the same slot fails idempotently.
                BoardRecurringTaskRunEntity receipt = runRepository.saveAndFlush(
                        new BoardRecurringTaskRunEntity(schedule.getId(), scheduledFor));

                List<String> checklistItems = List.of();
                String description = schedule.getDescription();
                if (schedule.getTemplateId() != null) {
                    var resolvedTemplate = templateService.resolveTemplate(board, schedule.getTemplateId());
                    if (resolvedTemplate.isPresent()) {
                        checklistItems = resolvedTemplate.get().checklistItems();
                        if (description == null) {
                            description = resolvedTemplate.get().descriptionTemplate();
                        }
                    }
                }

                UUID assigneeId = schedule.getAssigneeId();
                if (assigneeId != null && !permissionService.isMember(assigneeId, board.getWorkspaceId())) {
                    assigneeId = null;
                }
                UUID actorId = schedule.getCreatedBy() != null ? schedule.getCreatedBy() : DeletedUser.ID;

                TaskEntity task = templateService.createTaskWithChecklistLocked(
                        board,
                        column,
                        schedule.getTitle(),
                        description,
                        schedule.getPriority(),
                        schedule.getIssueType(),
                        schedule.getStoryPoints(),
                        assigneeId,
                        null,
                        checklistItems,
                        actorId);

                receipt.setTaskId(task.getId());
                runRepository.flush();

                Instant nextFutureSlot = BoardRecurringTaskService.advanceToFutureSlot(
                        schedule.getCadence(),
                        schedule.getIntervalValue(),
                        schedule.getDayOfWeek(),
                        schedule.getDayOfMonth(),
                        scheduledFor,
                        now);
                schedule.setLastRunAt(scheduledFor);
                schedule.setNextRunAt(nextFutureSlot);
                recurringRepository.flush();

                metrics.recordRecurringRunAfterCommit("success");
                log.info("Recurring task executed boardId={} scheduleId={} taskId={} scheduledFor={} nextRunAt={}",
                        board.getId(), scheduleId, task.getId(), scheduledFor, nextFutureSlot);
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(created);
        } catch (DataIntegrityViolationException duplicateOrConstraint) {
            Instant slot = claimedSlot[0];
            if (slot != null && runRepository.existsByRecurringTaskIdAndScheduledFor(scheduleId, slot)) {
                metrics.recordRecurringRun("duplicate_skipped");
                log.info("Skipped duplicate recurring task slot scheduleId={} scheduledFor={}", scheduleId, slot);
                advanceStaleScheduleAfterDuplicateReceipt(scheduleId, slot, now);
                return false;
            }
            metrics.recordRecurringRun("failed");
            log.warn("Recurring task execution failed with data integrity violation scheduleId={} exceptionType={}",
                    scheduleId, duplicateOrConstraint.getClass().getSimpleName());
            return false;
        } catch (BoardApiException apiException) {
            metrics.recordRecurringRun("failed");
            log.warn("Recurring task execution rejected scheduleId={} code={}", scheduleId, apiException.code());
            return false;
        } catch (RuntimeException exception) {
            metrics.recordRecurringRun("failed");
            log.error("Recurring task execution failed scheduleId={} exceptionType={}",
                    scheduleId, exception.getClass().getSimpleName());
            return false;
        }
    }

    private void advanceStaleScheduleAfterDuplicateReceipt(UUID scheduleId, Instant completedSlot, Instant now) {
        try {
            requiresNewTx.executeWithoutResult(status -> recurringRepository.claimForUpdate(scheduleId).ifPresent(schedule -> {
                if (completedSlot.equals(schedule.getNextRunAt().truncatedTo(ChronoUnit.MICROS))) {
                    Instant nextFutureSlot = BoardRecurringTaskService.advanceToFutureSlot(
                            schedule.getCadence(),
                            schedule.getIntervalValue(),
                            schedule.getDayOfWeek(),
                            schedule.getDayOfMonth(),
                            completedSlot,
                            now);
                    schedule.setLastRunAt(completedSlot);
                    schedule.setNextRunAt(nextFutureSlot);
                    recurringRepository.flush();
                }
            }));
        } catch (RuntimeException ignored) {
            // Next scheduler tick will safely reconcile.
        }
    }
}
