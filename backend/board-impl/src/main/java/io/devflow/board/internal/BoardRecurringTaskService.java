package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.CreateRecurringTaskRequest;
import io.devflow.board.api.RecurringCadence;
import io.devflow.board.api.RecurringTaskResponse;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.dto.PatchRecurringTaskRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardRecurringTaskEntity;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Admin-governed CRUD and deterministic cadence math for recurring board tasks (T-075). */
@Service
public class BoardRecurringTaskService {

    private static final Logger log = LoggerFactory.getLogger(BoardRecurringTaskService.class);
    static final int MAX_RECURRING_TASKS_PER_BOARD = 30;
    private static final int MAX_TITLE_CODE_POINTS = 255;
    private static final int MAX_DESCRIPTION_CODE_POINTS = 10_000;
    private static final Set<Integer> ALLOWED_STORY_POINTS = Set.of(1, 2, 3, 5, 8, 13, 21);

    private final BoardRecurringTaskRepository recurringRepository;
    private final BoardRecurringTaskRunRepository runRepository;
    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final BoardTaskTemplateService templateService;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardAuditService auditService;
    private final EntityManager entityManager;
    private final Clock clock;

    public BoardRecurringTaskService(
            BoardRecurringTaskRepository recurringRepository,
            BoardRecurringTaskRunRepository runRepository,
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            BoardTaskTemplateService templateService,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardAuditService auditService,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider) {
        this.recurringRepository = recurringRepository;
        this.runRepository = runRepository;
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.templateService = templateService;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.auditService = auditService;
        this.entityManager = entityManager;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true, timeout = 4)
    public List<RecurringTaskResponse> listSchedules(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        requireAccessibleBoard(boardId, actorId);
        return recurringRepository.findByBoardIdOrderByCreatedAtAscIdAsc(boardId).stream()
                .map(BoardRecurringTaskService::toResponse)
                .toList();
    }

    @Transactional(timeout = 6)
    public RecurringTaskResponse createSchedule(UUID boardId, CreateRecurringTaskRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Recurring task schedule data is required.");
        }
        if (recurringRepository.countByBoardId(boardId) >= MAX_RECURRING_TASKS_PER_BOARD) {
            throw BoardApiException.conflict("RECURRING_TASK_LIMIT_REACHED",
                    "A board may contain at most 30 recurring task schedules.");
        }
        if (request.columnId() == null || columnRepository.findByIdAndBoard_Id(request.columnId(), boardId).isEmpty()) {
            throw BoardApiException.badRequest("INVALID_COLUMN",
                    "columnId must reference a column on this board.");
        }

        BoardTaskTemplateService.ResolvedTemplate template = null;
        if (request.templateId() != null) {
            template = templateService.resolveAndEnsurePersistedTemplateLocked(board, request.templateId());
        }

        String title = cleanRequiredTitle(request.title());
        String description = request.description() != null
                ? cleanDescription(request.description())
                : (template != null ? template.descriptionTemplate() : null);
        io.devflow.board.internal.entity.TaskPriority priority = request.priority() != null
                ? io.devflow.board.internal.entity.TaskPriority.valueOf(request.priority().name())
                : (template != null ? template.defaultPriority() : io.devflow.board.internal.entity.TaskPriority.MEDIUM);
        io.devflow.board.internal.entity.TaskIssueType issueType = request.issueType() != null
                ? io.devflow.board.internal.entity.TaskIssueType.valueOf(request.issueType().name())
                : (template != null ? template.defaultIssueType() : io.devflow.board.internal.entity.TaskIssueType.TASK);
        Integer storyPoints = request.storyPoints() != null
                ? validateStoryPoints(request.storyPoints())
                : (template != null ? template.defaultStoryPoints() : null);
        if (request.assigneeId() != null && !permissionService.isMember(request.assigneeId(), board.getWorkspaceId())) {
            throw BoardApiException.invalidAssignee();
        }

        RecurrenceConfig recurrence = validateRecurrence(
                request.cadence(),
                request.intervalValue() == null ? 1 : request.intervalValue(),
                request.dayOfWeek(),
                request.dayOfMonth());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant nextRunAt = request.nextRunAt() != null
                ? normalizeTimestamp(request.nextRunAt())
                : computeInitialNextRunAt(recurrence, now);
        boolean enabled = request.enabled() == null || request.enabled();

        BoardRecurringTaskEntity saved = recurringRepository.saveAndFlush(new BoardRecurringTaskEntity(
                boardId,
                request.columnId(),
                template == null ? null : template.id(),
                title,
                description,
                priority,
                issueType,
                storyPoints,
                request.assigneeId(),
                recurrence.cadence(),
                recurrence.intervalValue(),
                recurrence.dayOfWeek(),
                recurrence.dayOfMonth(),
                nextRunAt,
                enabled,
                actorId));
        auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(), List.of("recurringTasks"));
        log.info("Board recurring task created correlationId={} boardId={} scheduleId={} cadence={}",
                BoardRequestContext.correlationId(), boardId, saved.getId(), saved.getCadence());
        return toResponse(saved);
    }

    @Transactional(timeout = 6)
    public RecurringTaskResponse updateSchedule(
            UUID boardId, UUID recurringTaskId, PatchRecurringTaskRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (request == null || request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }
        BoardRecurringTaskEntity schedule = recurringRepository.findByIdAndBoardId(recurringTaskId, boardId)
                .orElseThrow(BoardApiException::notFound);

        if (request.hasColumnId()) {
            if (request.columnId() == null
                    || columnRepository.findByIdAndBoard_Id(request.columnId(), boardId).isEmpty()) {
                throw BoardApiException.badRequest("INVALID_COLUMN",
                        "columnId must reference a column on this board.");
            }
            schedule.setColumnId(request.columnId());
        }
        if (request.hasTemplateId()) {
            if (request.templateId() == null) {
                schedule.setTemplateId(null);
            } else {
                var resolved = templateService.resolveAndEnsurePersistedTemplateLocked(board, request.templateId());
                schedule.setTemplateId(resolved.id());
            }
        }
        if (request.hasTitle()) {
            schedule.setTitle(cleanRequiredTitle(request.title()));
        }
        if (request.hasDescription()) {
            schedule.setDescription(cleanDescription(request.description()));
        }
        if (request.hasPriority()) {
            if (request.priority() == null) {
                throw BoardApiException.badRequest("INVALID_PRIORITY", "priority cannot be null.");
            }
            schedule.setPriority(io.devflow.board.internal.entity.TaskPriority.valueOf(request.priority().name()));
        }
        if (request.hasIssueType()) {
            if (request.issueType() == null) {
                throw BoardApiException.badRequest("INVALID_ISSUE_TYPE", "issueType cannot be null.");
            }
            schedule.setIssueType(io.devflow.board.internal.entity.TaskIssueType.valueOf(request.issueType().name()));
        }
        if (request.hasStoryPoints()) {
            schedule.setStoryPoints(validateStoryPoints(request.storyPoints()));
        }
        if (request.hasAssigneeId()) {
            if (request.assigneeId() != null
                    && !permissionService.isMember(request.assigneeId(), board.getWorkspaceId())) {
                throw BoardApiException.invalidAssignee();
            }
            schedule.setAssigneeId(request.assigneeId());
        }

        RecurringCadence effectiveCadence = request.hasCadence()
                ? request.cadence()
                : RecurringCadence.valueOf(schedule.getCadence().name());
        Integer effectiveInterval = request.hasIntervalValue() ? request.intervalValue() : schedule.getIntervalValue();
        Integer effectiveDayOfWeek = request.hasDayOfWeek()
                ? request.dayOfWeek()
                : (request.hasCadence() && effectiveCadence != RecurringCadence.WEEKLY ? null : schedule.getDayOfWeek());
        Integer effectiveDayOfMonth = request.hasDayOfMonth()
                ? request.dayOfMonth()
                : (request.hasCadence() && effectiveCadence != RecurringCadence.MONTHLY ? null : schedule.getDayOfMonth());
        RecurrenceConfig recurrence = validateRecurrence(
                effectiveCadence, effectiveInterval, effectiveDayOfWeek, effectiveDayOfMonth);
        schedule.setCadence(recurrence.cadence());
        schedule.setIntervalValue(recurrence.intervalValue());
        schedule.setDayOfWeek(recurrence.dayOfWeek());
        schedule.setDayOfMonth(recurrence.dayOfMonth());

        if (request.hasNextRunAt()) {
            if (request.nextRunAt() == null) {
                throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG", "nextRunAt cannot be null.");
            }
            schedule.setNextRunAt(normalizeTimestamp(request.nextRunAt()));
        } else if (request.hasCadence() || request.hasIntervalValue()
                || request.hasDayOfWeek() || request.hasDayOfMonth()) {
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (!schedule.getNextRunAt().isAfter(now)) {
                schedule.setNextRunAt(computeInitialNextRunAt(recurrence, now));
            }
        }
        if (request.hasEnabled()) {
            if (request.enabled() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "enabled must be true or false.");
            }
            schedule.setEnabled(request.enabled());
        }

        recurringRepository.flush();
        auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("recurringTasks"));
        log.info("Board recurring task updated correlationId={} boardId={} scheduleId={} enabled={}",
                BoardRequestContext.correlationId(), boardId, recurringTaskId, schedule.isEnabled());
        return toResponse(schedule);
    }

    @Transactional(timeout = 6)
    public void deleteSchedule(UUID boardId, UUID recurringTaskId) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        BoardRecurringTaskEntity schedule = recurringRepository.findByIdAndBoardId(recurringTaskId, boardId)
                .orElseThrow(BoardApiException::notFound);
        runRepository.deleteByRecurringTaskId(recurringTaskId);
        recurringRepository.delete(schedule);
        recurringRepository.flush();
        auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                List.of("recurringTasks", "deleted"));
        log.info("Board recurring task deleted correlationId={} boardId={} scheduleId={}",
                BoardRequestContext.correlationId(), boardId, recurringTaskId);
    }

    /**
     * Advances a schedule's {@code scheduledFor} slot to the first future slot strictly after
     * {@code now}, preventing catch-up task floods after downtime.
     */
    static Instant advanceToFutureSlot(
            io.devflow.board.internal.entity.RecurringCadence cadence,
            int intervalValue,
            Integer dayOfWeek,
            Integer dayOfMonth,
            Instant scheduledFor,
            Instant now) {
        ZonedDateTime cursor = scheduledFor.atZone(ZoneOffset.UTC);
        ZonedDateTime nowZdt = now.atZone(ZoneOffset.UTC);
        switch (cadence) {
            case DAILY -> {
                long daysBehind = ChronoUnit.DAYS.between(cursor, nowZdt);
                long steps = daysBehind >= 0 ? (daysBehind / intervalValue) + 1 : 1;
                cursor = cursor.plusDays(steps * intervalValue);
                while (!cursor.toInstant().isAfter(now)) {
                    cursor = cursor.plusDays(intervalValue);
                }
            }
            case WEEKLY -> {
                DayOfWeek targetDay = DayOfWeek.of(dayOfWeek == null ? 1 : dayOfWeek);
                if (cursor.getDayOfWeek() != targetDay) {
                    cursor = cursor.with(TemporalAdjusters.nextOrSame(targetDay));
                }
                if (!cursor.toInstant().isAfter(now)) {
                    long weeksBehind = ChronoUnit.WEEKS.between(cursor, nowZdt);
                    long steps = weeksBehind >= 0 ? (weeksBehind / intervalValue) + 1 : 1;
                    cursor = cursor.plusWeeks(steps * intervalValue);
                    while (!cursor.toInstant().isAfter(now)) {
                        cursor = cursor.plusWeeks(intervalValue);
                    }
                }
            }
            case MONTHLY -> {
                int targetDom = dayOfMonth == null ? 1 : dayOfMonth;
                cursor = cursor.withDayOfMonth(targetDom);
                if (!cursor.toInstant().isAfter(now)) {
                    long monthsBehind = ChronoUnit.MONTHS.between(cursor, nowZdt);
                    long steps = monthsBehind >= 0 ? (monthsBehind / intervalValue) + 1 : 1;
                    cursor = cursor.plusMonths(steps * intervalValue).withDayOfMonth(targetDom);
                    while (!cursor.toInstant().isAfter(now)) {
                        cursor = cursor.plusMonths(intervalValue).withDayOfMonth(targetDom);
                    }
                }
            }
        }
        return cursor.toInstant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant computeInitialNextRunAt(RecurrenceConfig config, Instant now) {
        ZonedDateTime nowZdt = now.atZone(ZoneOffset.UTC);
        ZonedDateTime candidate = switch (config.cadence()) {
            case DAILY -> nowZdt.plusDays(config.intervalValue());
            case WEEKLY -> {
                DayOfWeek targetDay = DayOfWeek.of(config.dayOfWeek());
                ZonedDateTime next = nowZdt.with(TemporalAdjusters.next(targetDay));
                yield next;
            }
            case MONTHLY -> {
                int dom = config.dayOfMonth();
                ZonedDateTime sameMonth = nowZdt.withDayOfMonth(dom);
                yield sameMonth.toInstant().isAfter(now)
                        ? sameMonth
                        : sameMonth.plusMonths(config.intervalValue()).withDayOfMonth(dom);
            }
        };
        return candidate.toInstant().truncatedTo(ChronoUnit.MICROS);
    }

    private static RecurrenceConfig validateRecurrence(
            RecurringCadence cadence, Integer intervalValue, Integer dayOfWeek, Integer dayOfMonth) {
        if (cadence == null || intervalValue == null) {
            throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                    "cadence and intervalValue are required.");
        }
        return switch (cadence) {
            case DAILY -> {
                if (intervalValue < 1 || intervalValue > 30 || dayOfWeek != null || dayOfMonth != null) {
                    throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                            "DAILY recurrence requires intervalValue 1..30 and no dayOfWeek/dayOfMonth.");
                }
                yield new RecurrenceConfig(
                        io.devflow.board.internal.entity.RecurringCadence.DAILY, intervalValue, null, null);
            }
            case WEEKLY -> {
                if (intervalValue < 1 || intervalValue > 12 || dayOfWeek == null
                        || dayOfWeek < 1 || dayOfWeek > 7 || dayOfMonth != null) {
                    throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                            "WEEKLY recurrence requires intervalValue 1..12, dayOfWeek 1..7, and no dayOfMonth.");
                }
                yield new RecurrenceConfig(
                        io.devflow.board.internal.entity.RecurringCadence.WEEKLY, intervalValue, dayOfWeek, null);
            }
            case MONTHLY -> {
                if (intervalValue < 1 || intervalValue > 12 || dayOfMonth == null
                        || dayOfMonth < 1 || dayOfMonth > 28 || dayOfWeek != null) {
                    throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                            "MONTHLY recurrence requires intervalValue 1..12, dayOfMonth 1..28, and no dayOfWeek.");
                }
                yield new RecurrenceConfig(
                        io.devflow.board.internal.entity.RecurringCadence.MONTHLY, intervalValue, null, dayOfMonth);
            }
        };
    }

    private BoardEntity requireAccessibleBoard(UUID boardId, UUID actorId) {
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, board.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        requireAccessibleBoard(boardId, actorId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(locked);
        if (!permissionService.isMember(actorId, locked.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return locked;
    }

    private void requireAdminOrOwner(UUID actorId, UUID workspaceId) {
        List<WorkspaceSummary> memberships;
        try {
            memberships = authApi.findWorkspacesForUser(actorId);
        } catch (RuntimeException exception) {
            throw BoardApiException.unavailable();
        }
        if (memberships == null) {
            throw BoardApiException.unavailable();
        }
        WorkspaceSummary membership = memberships.stream()
                .filter(item -> workspaceId.equals(item.id()))
                .findFirst()
                .orElseThrow(BoardApiException::notFound);
        if (!"ADMIN".equals(membership.role()) && !"OWNER".equals(membership.role())) {
            throw BoardApiException.recurringTaskForbidden();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static String cleanRequiredTitle(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "title is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        boolean hasVisible = Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
        if (!hasVisible) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "title must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TITLE_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "title exceeds 255 characters.");
        }
        return cleaned;
    }

    private static String cleanDescription(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.codePointCount(0, raw.length()) > MAX_DESCRIPTION_CODE_POINTS) {
            throw BoardApiException.badRequest("DESCRIPTION_TOO_LONG", "description exceeds 10000 characters.");
        }
        return raw;
    }

    private static Integer validateStoryPoints(Integer storyPoints) {
        if (storyPoints == null) {
            return null;
        }
        if (!ALLOWED_STORY_POINTS.contains(storyPoints)) {
            throw BoardApiException.badRequest("INVALID_STORY_POINTS",
                    "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
        }
        return storyPoints;
    }

    private static Instant normalizeTimestamp(Instant value) {
        try {
            int year = value.atOffset(ZoneOffset.UTC).getYear();
            if (year < 1 || year > 9999) {
                throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                        "nextRunAt must be between years 0001 and 9999.");
            }
            return value.truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeException exception) {
            throw BoardApiException.badRequest("INVALID_RECURRENCE_CONFIG",
                    "nextRunAt is outside the supported range.");
        }
    }

    private static RecurringTaskResponse toResponse(BoardRecurringTaskEntity entity) {
        return new RecurringTaskResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getColumnId(),
                entity.getTemplateId(),
                entity.getTitle(),
                entity.getDescription(),
                TaskPriority.valueOf(entity.getPriority().name()),
                TaskIssueType.valueOf(entity.getIssueType().name()),
                entity.getStoryPoints(),
                entity.getAssigneeId(),
                RecurringCadence.valueOf(entity.getCadence().name()),
                entity.getIntervalValue(),
                entity.getDayOfWeek(),
                entity.getDayOfMonth(),
                entity.getNextRunAt(),
                entity.getLastRunAt(),
                entity.isEnabled(),
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private record RecurrenceConfig(
            io.devflow.board.internal.entity.RecurringCadence cadence,
            int intervalValue,
            Integer dayOfWeek,
            Integer dayOfMonth) {
    }
}
