package io.devflow.board.internal;

import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskRunEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository.DueScheduleCandidate;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.common.event.DeletedUser;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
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
 * <p>Follows DevFlow's global lock hierarchy ({@code boards -> child rows}) inside an isolated
 * {@code REQUIRES_NEW} transaction (6s timeout): locks the owning Board with
 * {@code FOR UPDATE SKIP LOCKED} first, then claims the schedule with
 * {@code FOR UPDATE SKIP LOCKED}, and writes a unique {@code (recurring_task_id, scheduled_for)}
 * receipt row into {@code board_recurring_task_runs} BEFORE instantiating the task. Multi-tenant
 * fairness is preserved by filtering archived boards in the due query, keyset-cursoring past
 * skipped/failing rows within a bounded tick budget, continuing there on the next tick, and backing
 * off full-column schedules.
 */
@Component
public class BoardRecurringTaskScheduler {

    private static final Logger log = LoggerFactory.getLogger(BoardRecurringTaskScheduler.class);
    private static final int PAGE_SIZE = 25;
    private static final int MAX_EXECUTED_PER_TICK = 25;
    private static final int MAX_SCANNED_PER_TICK = 100;
    private static final int WRITE_TX_TIMEOUT_SECONDS = 6;
    private static final long FULL_COLUMN_BACKOFF_MINUTES = 5;

    /**
     * Surrounds one due run before its transaction opens. A deployment that keeps membership in another service
     * obtains its answers here, and throws without running when it cannot. The monolith has none.
     */
    @FunctionalInterface
    public interface RunAccess {
        boolean run(UUID scheduleId, BooleanSupplier run);
    }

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
    private final BoardWorkspaceWriteFence writeFence;
    private final RunAccess runAccess;
    /**
     * Where the last tick ran out of budget, or null when it saw every due schedule. Starting over each time would
     * let 100 schedules that keep failing hide all later ones. A restart only begins the round again.
     */
    private volatile Round unfinished;

    /** @param until what became due later waits for the next round, or a steady inflow would keep this one going */
    private record Round(DueScheduleCandidate after, Instant until) {
    }

    @org.springframework.beans.factory.annotation.Autowired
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
            @Value("${devflow.board.recurring.enabled:true}") boolean enabled,
            BoardWorkspaceWriteFence writeFence,
            ObjectProvider<RunAccess> runAccess) {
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
        this.writeFence = writeFence;
        this.runAccess = runAccess.getIfAvailable(() -> (scheduleId, run) -> run.getAsBoolean());
    }

    @Scheduled(fixedDelayString = "${devflow.board.recurring.poll-interval:PT1M}")
    public void pollDueSchedules() {
        if (!enabled) {
            return;
        }
        runDueNow();
    }

    /** Processes up to 25 due recurring task schedules (scanning up to 100) as of the current clock instant. */
    public int runDueNow() {
        return runDueNow(clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    /**
     * Deterministic entrypoint used by tests to process due recurring schedules as of
     * {@code referenceNow}, cursoring past skipped/failing rows so one tenant cannot starve others. A tick that
     * runs out of budget is continued by the next one, so every due schedule gets its turn.
     */
    public int runDueNow(Instant referenceNow) {
        Instant now = referenceNow.truncatedTo(ChronoUnit.MICROS);
        int created = 0;
        var seen = new HashSet<UUID>();
        Round round = unfinished;
        DueScheduleCandidate cursor = round == null ? null : round.after();
        Instant until = round == null || round.until().isAfter(now) ? now : round.until();
        boolean fromFront = cursor == null;

        while (created < MAX_EXECUTED_PER_TICK && seen.size() < MAX_SCANNED_PER_TICK) {
            int pageLimit = Math.min(PAGE_SIZE, MAX_SCANNED_PER_TICK - seen.size());
            List<DueScheduleCandidate> batch;
            try {
                batch = cursor == null
                        ? recurringRepository.findDueEnabledCandidates(until, PageRequest.of(0, pageLimit))
                        : recurringRepository.findDueEnabledCandidatesAfter(
                                until, cursor.nextRunAt(), cursor.id(), PageRequest.of(0, pageLimit));
            } catch (RuntimeException exception) {
                log.error("Recurring task due-schedule query failed exceptionType={}",
                        exception.getClass().getSimpleName());
                return created;
            }
            for (DueScheduleCandidate candidate : batch) {
                if (!seen.add(candidate.id())) {
                    // The front has caught up with where this tick began: every due schedule had its turn.
                    unfinished = null;
                    return created;
                }
                cursor = candidate;
                if (executeDueSchedule(candidate.id(), candidate.boardId(), now)
                        && ++created >= MAX_EXECUTED_PER_TICK) {
                    break;
                }
            }
            if (created < MAX_EXECUTED_PER_TICK && batch.size() < pageLimit) {
                cursor = null;
                if (fromFront) {
                    break;
                }
                fromFront = true;
                until = now;
            }
        }
        unfinished = cursor == null ? null : new Round(cursor, until);
        return created;
    }

    /** Executes one due schedule safely inside its own bounded REQUIRES_NEW transaction. */
    public boolean executeDueSchedule(UUID scheduleId, Instant referenceNow) {
        return executeDueSchedule(scheduleId, null, referenceNow);
    }

    private boolean executeDueSchedule(UUID scheduleId, UUID boardIdHint, Instant referenceNow) {
        boolean[] started = new boolean[1];
        try {
            return runAccess.run(scheduleId, () -> {
                started[0] = true;
                return executeWithAccess(scheduleId, boardIdHint, referenceNow);
            });
        } catch (RuntimeException unavailable) {
            if (started[0]) throw unavailable; // The run itself failed, not the membership answer.
            // The schedule is not moved on, so the next poll tries this slot again.
            metrics.recordRecurringRun("skipped_unavailable");
            log.warn("Recurring run skipped, membership unavailable scheduleId={} exceptionType={}",
                    scheduleId, unavailable.getClass().getSimpleName());
            return false;
        }
    }

    private boolean executeWithAccess(UUID scheduleId, UUID boardIdHint, Instant referenceNow) {
        Instant now = referenceNow.truncatedTo(ChronoUnit.MICROS);
        Instant[] claimedSlot = new Instant[1];
        UUID[] resolvedBoardId = new UUID[]{boardIdHint};
        try {
            Boolean created = requiresNewTx.execute(status -> {
                UUID boardId = resolvedBoardId[0];
                if (boardId == null) {
                    boardId = recurringRepository.findBoardIdById(scheduleId).orElse(null);
                    resolvedBoardId[0] = boardId;
                }
                if (boardId == null) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }

                // Level 2 shared 0x7064 write fence before Level 4 UserWriteLock and Level 6 boards row lock (T-064).
                UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElse(null);
                if (workspaceId == null || (writeFence != null && !writeFence.isAllowed(workspaceId))) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }

                // Pre-check assignee membership BEFORE locking the board row (Level 4 before Level 6).
                UUID precheckedAssigneeId = recurringRepository.findById(scheduleId)
                        .map(BoardRecurringTaskEntity::getAssigneeId)
                        .orElse(null);
                boolean precheckedAssigneeIsMember = precheckedAssigneeId != null
                        && permissionService.isMember(precheckedAssigneeId, workspaceId);

                // Global lock hierarchy: ALWAYS lock boards FIRST before locking child recurring rows.
                BoardEntity board = boardRepository.findByIdForUpdateSkipLocked(boardId).orElse(null);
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

                Optional<BoardRecurringTaskEntity> claimed = recurringRepository.claimForUpdate(scheduleId);
                if (claimed.isEmpty()) {
                    metrics.recordRecurringRun("skipped");
                    return Boolean.FALSE;
                }
                BoardRecurringTaskEntity schedule = claimed.get();
                if (!schedule.getBoardId().equals(board.getId())
                        || !schedule.isEnabled()
                        || schedule.getNextRunAt().isAfter(now)) {
                    metrics.recordRecurringRun("skipped");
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
                if (assigneeId != null) {
                    if (!assigneeId.equals(precheckedAssigneeId)) {
                        // Assignee changed concurrently after pre-check; skip this tick so the next tick
                        // locks UserWriteLock(newAssignee) in strict Level 4 -> Level 6 order.
                        metrics.recordRecurringRun("skipped");
                        return Boolean.FALSE;
                    }
                    if (!precheckedAssigneeIsMember) {
                        assigneeId = null;
                    }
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
                advanceStaleScheduleAfterDuplicateReceipt(scheduleId, resolvedBoardId[0], slot, now);
                return false;
            }
            metrics.recordRecurringRun("failed");
            log.warn("Recurring task execution failed with data integrity violation scheduleId={} exceptionType={}",
                    scheduleId, duplicateOrConstraint.getClass().getSimpleName());
            return false;
        } catch (BoardApiException apiException) {
            metrics.recordRecurringRun("failed");
            log.warn("Recurring task execution rejected scheduleId={} code={}", scheduleId, apiException.code());
            if ("TASK_LIMIT_REACHED".equals(apiException.code())) {
                deferScheduleAfterCapacityLimit(scheduleId, resolvedBoardId[0], now);
            }
            return false;
        } catch (RuntimeException exception) {
            metrics.recordRecurringRun("failed");
            log.error("Recurring task execution failed scheduleId={} exceptionType={}",
                    scheduleId, exception.getClass().getSimpleName());
            return false;
        }
    }

    private void advanceStaleScheduleAfterDuplicateReceipt(
            UUID scheduleId, UUID boardIdHint, Instant completedSlot, Instant now) {
        try {
            requiresNewTx.executeWithoutResult(status -> {
                UUID boardId = boardIdHint != null
                        ? boardIdHint
                        : recurringRepository.findBoardIdById(scheduleId).orElse(null);
                if (boardId == null || boardRepository.findByIdForUpdateSkipLocked(boardId).isEmpty()) {
                    return;
                }
                recurringRepository.claimForUpdate(scheduleId).ifPresent(schedule -> {
                    if (schedule.getBoardId().equals(boardId)
                            && completedSlot.equals(schedule.getNextRunAt().truncatedTo(ChronoUnit.MICROS))) {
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
                });
            });
        } catch (RuntimeException ignored) {
            // Next scheduler tick will safely reconcile.
        }
    }

    private void deferScheduleAfterCapacityLimit(UUID scheduleId, UUID boardIdHint, Instant now) {
        try {
            requiresNewTx.executeWithoutResult(status -> {
                UUID boardId = boardIdHint != null
                        ? boardIdHint
                        : recurringRepository.findBoardIdById(scheduleId).orElse(null);
                if (boardId == null || boardRepository.findByIdForUpdateSkipLocked(boardId).isEmpty()) {
                    return;
                }
                recurringRepository.claimForUpdate(scheduleId).ifPresent(schedule -> {
                    Instant backoff = now.plus(FULL_COLUMN_BACKOFF_MINUTES, ChronoUnit.MINUTES);
                    if (schedule.getBoardId().equals(boardId)
                            && schedule.isEnabled()
                            && !schedule.getNextRunAt().isAfter(now)) {
                        schedule.setNextRunAt(backoff);
                        recurringRepository.flush();
                    }
                });
            });
        } catch (RuntimeException ignored) {
            // Best-effort backoff; next tick will continue cursoring cleanly.
        }
    }
}
