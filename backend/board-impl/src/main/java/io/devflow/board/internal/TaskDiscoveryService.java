package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.MyTaskItem;
import io.devflow.board.api.MyTaskPageResponse;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.WorkspaceTaskSearchItem;
import io.devflow.board.api.WorkspaceTaskSearchPageResponse;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.repository.MyTaskRow;
import io.devflow.board.internal.repository.TaskBlockedCountRow;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskSearchRow;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Board-owned read model for workspace search and the caller's assignments (T-055).
 *
 * <p>Both reads are bounded, authorization-aware and private: every result and count predicate carries the active
 * board/task scope, and no search text or identity reaches logs or metric labels.
 */
@Service
public class TaskDiscoveryService {

    static final int MIN_QUERY_CODE_POINTS = 3;
    static final int MAX_QUERY_CODE_POINTS = 120;
    static final int MAX_PAGE_SIZE = 50;
    static final int DEFAULT_PAGE_SIZE = 20;
    static final long MAX_OFFSET = 10_000;

    private static final Pattern TASK_KEY = Pattern.compile("^[Tt]-(\\d{3,4})$");
    private static final Logger log = LoggerFactory.getLogger(TaskDiscoveryService.class);

    private final TaskRepository taskRepository;
    private final TaskLinkRepository taskLinkRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardDiscoveryRateLimiter rateLimiter;
    private final BoardDiscoveryMetrics metrics;

    public TaskDiscoveryService(
            TaskRepository taskRepository,
            TaskLinkRepository taskLinkRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardDiscoveryRateLimiter rateLimiter,
            BoardDiscoveryMetrics metrics) {
        this.taskRepository = taskRepository;
        this.taskLinkRepository = taskLinkRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
    }

    @Transactional(readOnly = true, timeout = 4, isolation = Isolation.REPEATABLE_READ)
    public WorkspaceTaskSearchPageResponse search(UUID workspaceId, String rawQuery, int page, int size) {
        UUID actorId = actorProvider.requireUserId();
        String query = normalizeQuery(rawQuery);
        validatePage(page, size);
        checkLimit(actorId, BoardDiscoveryMetrics.SEARCH);
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }

        int taskNumber = taskNumber(query);
        String pattern = likePattern(query);
        long startedAt = System.nanoTime();
        try {
            Page<TaskSearchRow> result = taskRepository.searchActiveWorkspaceTasks(
                    workspaceId, taskNumber, pattern, PageRequest.of(page, size));
            metrics.record(BoardDiscoveryMetrics.SEARCH, result.getNumberOfElements(),
                    System.nanoTime() - startedAt);
            return new WorkspaceTaskSearchPageResponse(
                    result.getContent().stream().map(TaskDiscoveryService::toSearchItem).toList(),
                    page, size, result.getTotalElements(), result.getTotalPages());
        } catch (BoardApiException exception) {
            metrics.failed(BoardDiscoveryMetrics.SEARCH, "request_rejected");
            throw exception;
        } catch (QueryTimeoutException | TransactionTimedOutException exception) {
            metrics.failed(BoardDiscoveryMetrics.SEARCH, "timeout");
            log.warn("Workspace search timed out; correlationId={}", BoardRequestContext.correlationId());
            throw BoardApiException.discoveryUnavailable();
        } catch (RuntimeException exception) {
            metrics.failed(BoardDiscoveryMetrics.SEARCH, "query_failed");
            log.error("Workspace search failed; correlationId={}, exceptionType={}",
                    BoardRequestContext.correlationId(), exception.getClass().getSimpleName());
            throw BoardApiException.discoveryUnavailable();
        }
    }

    @Transactional(readOnly = true, timeout = 4, isolation = Isolation.REPEATABLE_READ)
    public MyTaskPageResponse myTasks(
            UUID workspaceId,
            String rawPriority,
            String rawStatus,
            String rawDueFrom,
            String rawDueTo,
            String rawTimeZone,
            String rawBlocked,
            String rawSort,
            String rawDirection,
            int page,
            int size) {
        UUID actorId = actorProvider.requireUserId();
        validatePage(page, size);
        TaskPriority priority = parsePriority(rawPriority);
        ColumnStatusCategory status = parseStatus(rawStatus);
        DateRange dueRange = parseDateRange(rawDueFrom, rawDueTo, parseTimeZone(rawTimeZone));
        int blockedFilter = parseBlocked(rawBlocked);
        SortKey sort = parseSort(rawSort);
        boolean ascending = parseDirection(rawDirection);
        checkLimit(actorId, BoardDiscoveryMetrics.MY_TASKS);

        List<WorkspaceSummary> workspaces = readWorkspaces(actorId);
        if (workspaceId != null && workspaces.stream().noneMatch(workspace -> workspaceId.equals(workspace.id()))) {
            throw BoardApiException.notFound();
        }
        List<UUID> workspaceIds = (workspaceId != null
                ? List.of(workspaceId)
                : workspaces.stream().map(WorkspaceSummary::id).filter(Objects::nonNull).distinct().toList());
        if (workspaceIds.isEmpty()) {
            metrics.record(BoardDiscoveryMetrics.MY_TASKS, 0, 0);
            return new MyTaskPageResponse(List.of(), page, size, 0, 0);
        }

        StatusCategory entityStatus = status == null ? null : StatusCategory.valueOf(status.name());
        io.devflow.board.internal.entity.TaskPriority entityPriority =
                priority == null ? null : io.devflow.board.internal.entity.TaskPriority.valueOf(priority.name());
        PageRequest pageRequest = PageRequest.of(page, size);
        long startedAt = System.nanoTime();
        try {
            Page<MyTaskRow> result = switch (sort) {
                case DUE_DATE -> ascending
                        ? taskRepository.findMyTasksByDueDateAsc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest)
                        : taskRepository.findMyTasksByDueDateDesc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest);
                case PRIORITY -> ascending
                        ? taskRepository.findMyTasksByPriorityAsc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest)
                        : taskRepository.findMyTasksByPriorityDesc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest);
                case STATUS -> ascending
                        ? taskRepository.findMyTasksByStatusAsc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest)
                        : taskRepository.findMyTasksByStatusDesc(actorId, workspaceIds, entityStatus,
                                entityPriority, dueRange.from(), dueRange.toExclusive(),
                                dueRange.filtered() ? 1 : 0, blockedFilter, pageRequest);
            };
            Set<UUID> blockedTaskIds = blockedTaskIds(result.getContent());
            metrics.record(BoardDiscoveryMetrics.MY_TASKS, result.getNumberOfElements(),
                    System.nanoTime() - startedAt);
            var names = workspaces.stream()
                    .filter(workspace -> workspace.id() != null)
                    .collect(Collectors.toMap(WorkspaceSummary::id, WorkspaceSummary::name, (left, right) -> left));
            return new MyTaskPageResponse(
                    result.getContent().stream()
                            .map(row -> toMyTaskItem(row, names.getOrDefault(row.workspaceId(), null),
                                    blockedTaskIds.contains(row.taskId())))
                            .toList(),
                    page, size, result.getTotalElements(), result.getTotalPages());
        } catch (QueryTimeoutException | TransactionTimedOutException exception) {
            metrics.failed(BoardDiscoveryMetrics.MY_TASKS, "timeout");
            log.warn("My tasks read timed out; correlationId={}", BoardRequestContext.correlationId());
            throw BoardApiException.discoveryUnavailable();
        } catch (RuntimeException exception) {
            metrics.failed(BoardDiscoveryMetrics.MY_TASKS, "query_failed");
            log.error("My tasks read failed; correlationId={}, exceptionType={}",
                    BoardRequestContext.correlationId(), exception.getClass().getSimpleName());
            throw BoardApiException.discoveryUnavailable();
        }
    }

    private List<WorkspaceSummary> readWorkspaces(UUID actorId) {
        try {
            return List.copyOf(Objects.requireNonNullElse(authApi.findWorkspacesForUser(actorId), List.of()));
        } catch (RuntimeException exception) {
            metrics.failed(BoardDiscoveryMetrics.MY_TASKS, "authority_read");
            log.error("My tasks workspace read failed; correlationId={}, exceptionType={}",
                    BoardRequestContext.correlationId(), exception.getClass().getSimpleName());
            throw BoardApiException.discoveryUnavailable();
        }
    }

    private Set<UUID> blockedTaskIds(List<MyTaskRow> rows) {
        if (rows.isEmpty()) {
            return Set.of();
        }
        return taskLinkRepository
                .countActiveBlockersByBlockedTaskIds(rows.stream().map(MyTaskRow::taskId).toList())
                .stream().map(TaskBlockedCountRow::taskId).collect(Collectors.toSet());
    }

    private void checkLimit(UUID actorId, String endpoint) {
        try {
            rateLimiter.check(actorId, endpoint);
        } catch (BoardApiException exception) {
            metrics.throttled(endpoint);
            throw exception;
        }
    }

    private static WorkspaceTaskSearchItem toSearchItem(TaskSearchRow row) {
        return new WorkspaceTaskSearchItem(
                row.taskId(), row.workspaceId(), row.boardId(), row.boardName(), taskKey(row.taskNumber()),
                row.title(), ColumnStatusCategory.valueOf(row.statusCategory().name()),
                TaskPriority.valueOf(row.priority().name()), row.dueDate());
    }

    private static MyTaskItem toMyTaskItem(MyTaskRow row, String workspaceName, boolean blocked) {
        return new MyTaskItem(
                row.taskId(), taskKey(row.taskNumber()), row.title(), row.columnId(), row.boardId(), row.boardName(),
                row.workspaceId(), workspaceName, ColumnStatusCategory.valueOf(row.statusCategory().name()),
                TaskPriority.valueOf(row.priority().name()), row.dueDate(), blocked);
    }

    private static String taskKey(Integer taskNumber) {
        return taskNumber == null ? null : String.format(Locale.ROOT, "T-%03d", taskNumber);
    }

    private static String normalizeQuery(String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.strip();
        int codePoints = query.codePointCount(0, query.length());
        if (codePoints < MIN_QUERY_CODE_POINTS || codePoints > MAX_QUERY_CODE_POINTS) {
            throw BoardApiException.badRequest("INVALID_QUERY",
                    "q must contain between 3 and 120 characters.");
        }
        return query;
    }

    private static int taskNumber(String query) {
        Matcher matcher = TASK_KEY.matcher(query);
        if (!matcher.matches()) {
            return -1;
        }
        try {
            int number = Integer.parseInt(matcher.group(1));
            return number >= 1 && number <= 9999 ? number : -1;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private static String likePattern(String query) {
        String escaped = query.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE || (long) page * size > MAX_OFFSET) {
            throw BoardApiException.badRequest("INVALID_PAGE",
                    "page must be non-negative, size must be 1..50 and the offset must not exceed 10000.");
        }
    }

    private static TaskPriority parsePriority(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return TaskPriority.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw BoardApiException.badRequest("INVALID_PRIORITY", "priority must be LOW, MEDIUM, HIGH or URGENT.");
        }
    }

    private static ColumnStatusCategory parseStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return ColumnStatusCategory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw BoardApiException.badRequest("INVALID_STATUS",
                    "status must be TODO, IN_PROGRESS, IN_REVIEW or DONE.");
        }
    }

    /** 0 = no filter, 1 = only tasks with an active blocker, 2 = only tasks without one. */
    private static int parseBlocked(String raw) {
        if (!StringUtils.hasText(raw)) {
            return 0;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "true" -> 1;
            case "false" -> 2;
            default -> throw BoardApiException.badRequest("INVALID_BLOCKED", "blocked must be true or false.");
        };
    }

    private static SortKey parseSort(String raw) {
        if (!StringUtils.hasText(raw)) {
            return SortKey.DUE_DATE;
        }
        return switch (raw.trim()) {
            case "dueDate" -> SortKey.DUE_DATE;
            case "priority" -> SortKey.PRIORITY;
            case "status" -> SortKey.STATUS;
            default -> throw BoardApiException.badRequest("INVALID_SORT", "sort must be dueDate, priority or status.");
        };
    }

    private static boolean parseDirection(String raw) {
        if (!StringUtils.hasText(raw)) {
            return true;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "asc" -> true;
            case "desc" -> false;
            default -> throw BoardApiException.badRequest("INVALID_DIRECTION", "direction must be asc or desc.");
        };
    }

    /** Both dates are whole calendar days in {@code zone}, so a caller filters by the days they see on screen. */
    private static DateRange parseDateRange(String rawDueFrom, String rawDueTo, ZoneId zone) {
        LocalDate from = parseDate(rawDueFrom, "dueFrom");
        LocalDate to = parseDate(rawDueTo, "dueTo");
        if (from != null && to != null && from.isAfter(to)) {
            throw BoardApiException.badRequest("INVALID_DATE_RANGE", "dueFrom must not be after dueTo.");
        }
        Instant start = from == null
                ? LocalDate.of(1, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant()
                : from.atStartOfDay(zone).toInstant();
        Instant endExclusive;
        try {
            endExclusive = to == null
                    ? LocalDate.of(10000, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant()
                    : to.plusDays(1).atStartOfDay(zone).toInstant();
        } catch (DateTimeException | ArithmeticException exception) {
            throw BoardApiException.badRequest("INVALID_DATE", "dueTo is outside the supported range.");
        }
        return new DateRange(start, endExclusive, from != null || to != null);
    }

    private static ZoneId parseTimeZone(String raw) {
        if (!StringUtils.hasText(raw)) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(raw.trim());
        } catch (DateTimeException exception) {
            throw BoardApiException.badRequest("INVALID_TIME_ZONE",
                    "timeZone must be an IANA time zone such as Asia/Ho_Chi_Minh.");
        }
    }

    private static LocalDate parseDate(String raw, String field) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeException exception) {
            throw BoardApiException.badRequest("INVALID_DATE", field + " must use the ISO date format YYYY-MM-DD.");
        }
    }

    private enum SortKey {
        DUE_DATE,
        PRIORITY,
        STATUS
    }

    private record DateRange(Instant from, Instant toExclusive, boolean filtered) {
    }
}
