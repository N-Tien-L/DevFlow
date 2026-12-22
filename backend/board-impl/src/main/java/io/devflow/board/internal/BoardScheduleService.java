package io.devflow.board.internal;

import io.devflow.board.api.BoardScheduleColumnItem;
import io.devflow.board.api.BoardScheduleResponse;
import io.devflow.board.api.BoardScheduleTaskItem;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLabelResponse;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.repository.TaskLinkEdgeRow;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Bounded read-only schedule projection powering Timeline (Gantt) and Calendar board views.
 *
 * <p>Authentication, rate limiting, date-window validation, and workspace membership verification
 * execute before opening the bounded 5-second read-only transaction. Labels and blocker references
 * are batch-loaded to prevent N+1 queries.
 */
@Service
public class BoardScheduleService {

    static final int MAX_WINDOW_DAYS = 366;
    static final int MAX_SCHEDULE_TASKS = 2_000;
    private static final Pattern STRICT_DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final DateTimeFormatter STRICT_ISO_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAnalyticsRateLimiter rateLimiter;
    private final TaskLabelReader labelReader;
    private final TaskAssigneeReader assigneeReader;
    private final TaskLinkRepository taskLinkRepository;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final TransactionTemplate readTx;
    private final Clock clock;

    @Autowired
    public BoardScheduleService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            TaskLabelReader labelReader,
            ObjectProvider<TaskAssigneeReader> assigneeReaderProvider,
            TaskLinkRepository taskLinkRepository,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider) {
        this(jdbcTemplate, actorProvider, permissionService, rateLimiter, labelReader,
                assigneeReaderProvider == null ? null : assigneeReaderProvider.getIfAvailable(),
                taskLinkRepository,
                meterRegistryProvider, transactionManager, clockProvider.getIfAvailable(Clock::systemUTC));
    }

    BoardScheduleService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            TaskLabelReader labelReader,
            TaskLinkRepository taskLinkRepository,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this(jdbcTemplate, actorProvider, permissionService, rateLimiter, labelReader, null,
                taskLinkRepository, meterRegistryProvider, transactionManager, clock);
    }

    private BoardScheduleService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            TaskLabelReader labelReader,
            TaskAssigneeReader assigneeReader,
            TaskLinkRepository taskLinkRepository,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.labelReader = labelReader;
        this.assigneeReader = assigneeReader;
        this.taskLinkRepository = taskLinkRepository;
        this.meterRegistryProvider = meterRegistryProvider;
        this.clock = clock;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public BoardScheduleResponse getSchedule(UUID boardId, String fromRaw, String toRaw) {
        long startNanos = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            DateWindow window = resolveWindow(fromRaw, toRaw);
            UUID workspaceId = requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> loadSchedule(boardId, workspaceId, window));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } catch (QueryTimeoutException | TransactionTimedOutException ex) {
            outcome = "timeout";
            throw ex;
        } catch (RuntimeException ex) {
            outcome = "error";
            throw ex;
        } finally {
            recordMetrics(outcome, startNanos);
        }
    }

    private BoardScheduleResponse loadSchedule(UUID boardId, UUID workspaceId, DateWindow window) {
        Instant now = clock.instant();
        Instant fromStartUtc = window.from().atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant toEndExclusiveUtc = window.to().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        Map<String, Object> boardParams = Map.of("boardId", boardId);

        List<BoardScheduleColumnItem> columns = jdbc.query("""
                SELECT c.id,
                       c.name,
                       c.status_category,
                       c.wip_limit,
                       COUNT(t.id) AS active_task_count
                FROM columns c
                LEFT JOIN tasks t ON t.column_id = c.id AND t.is_archived = FALSE
                WHERE c.board_id = :boardId
                GROUP BY c.id, c.name, c.status_category, c.wip_limit, c.position
                ORDER BY c.position ASC, c.id ASC
                """, boardParams, (rs, rowNum) -> {
            Integer wipLimit = toNullableInt(rs.getObject("wip_limit"));
            int activeCount = ((Number) rs.getObject("active_task_count")).intValue();
            return new BoardScheduleColumnItem(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    ColumnStatusCategory.valueOf(rs.getString("status_category")),
                    wipLimit,
                    activeCount,
                    wipLimit != null && activeCount > wipLimit);
        });

        Integer unscheduledRaw = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                  AND t.is_archived = FALSE
                  AND t.start_date IS NULL
                  AND t.due_date IS NULL
                """, boardParams, Integer.class);
        int unscheduledCount = unscheduledRaw == null ? 0 : unscheduledRaw;

        MapSqlParameterSource taskParams = new MapSqlParameterSource()
                .addValue("boardId", boardId)
                .addValue("fromStart", Timestamp.from(fromStartUtc))
                .addValue("toEndExclusive", Timestamp.from(toEndExclusiveUtc));

        String taskSql = """
                SELECT t.id,
                       t.task_number,
                       t.column_id,
                       c.name AS column_name,
                       c.status_category,
                       t.title,
                       t.priority,
                       t.issue_type,
                       t.story_points,
                       t.assignee_id,
                       t.start_date,
                       t.due_date,
                       t.position,
                       t.version,
                       t.updated_at
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                  AND t.is_archived = FALSE
                  AND (t.start_date IS NOT NULL OR t.due_date IS NOT NULL)
                  AND COALESCE(t.start_date, t.due_date) < :toEndExclusive
                  AND COALESCE(t.due_date, t.start_date) >= :fromStart
                ORDER BY COALESCE(t.start_date, t.due_date) ASC,
                         COALESCE(t.due_date, t.start_date) ASC,
                         t.id ASC
                LIMIT %d
                """.formatted(MAX_SCHEDULE_TASKS + 1);

        List<ScheduledTaskRow> rows = jdbc.query(taskSql, taskParams, (rs, rowNum) -> {
            Integer taskNumber = toNullableInt(rs.getObject("task_number"));
            String issueTypeRaw = rs.getString("issue_type");
            return new ScheduledTaskRow(
                    rs.getObject("id", UUID.class),
                    taskNumber == null ? null : String.format(Locale.ROOT, "T-%03d", taskNumber),
                    rs.getObject("column_id", UUID.class),
                    rs.getString("column_name"),
                    ColumnStatusCategory.valueOf(rs.getString("status_category")),
                    rs.getString("title"),
                    TaskPriority.valueOf(rs.getString("priority")),
                    issueTypeRaw == null ? TaskIssueType.TASK : TaskIssueType.valueOf(issueTypeRaw),
                    toNullableInt(rs.getObject("story_points")),
                    rs.getObject("assignee_id", UUID.class),
                    toInstant(rs.getTimestamp("start_date")),
                    toInstant(rs.getTimestamp("due_date")),
                    rs.getInt("position"),
                    rs.getLong("version"),
                    toInstant(rs.getTimestamp("updated_at")));
        });

        boolean truncated = rows.size() > MAX_SCHEDULE_TASKS;
        if (truncated) {
            rows = rows.subList(0, MAX_SCHEDULE_TASKS);
        }

        List<BoardScheduleTaskItem> items;
        if (rows.isEmpty()) {
            items = List.of();
        } else {
            List<UUID> taskIds = rows.stream().map(ScheduledTaskRow::id).toList();
            Map<UUID, List<TaskLabelResponse>> labelsByTask = labelReader.labelsByTaskIds(taskIds);
            Map<UUID, List<UUID>> assigneesByTask = assigneeReader == null
                    ? Map.of()
                    : assigneeReader.assigneeIdsByTaskIds(taskIds);
            Map<UUID, List<UUID>> blockersByTask = new LinkedHashMap<>();
            for (TaskLinkEdgeRow edge : taskLinkRepository.findActiveBlockerEdgesByBlockedTaskIds(taskIds)) {
                blockersByTask.computeIfAbsent(edge.blockedTaskId(), ignored -> new ArrayList<>())
                        .add(edge.blockerTaskId());
            }
            items = new ArrayList<>(rows.size());
            for (ScheduledTaskRow row : rows) {
                List<UUID> blockedByIds = blockersByTask.getOrDefault(row.id(), List.of());
                List<UUID> taskAssigneeIds = TaskAssigneeReader.resolveWithFallback(
                        row.id(), row.assigneeId(), assigneesByTask);
                items.add(new BoardScheduleTaskItem(
                        row.id(),
                        row.taskKey(),
                        row.columnId(),
                        row.columnName(),
                        row.statusCategory(),
                        row.title(),
                        row.priority(),
                        row.issueType(),
                        row.storyPoints(),
                        taskAssigneeIds.isEmpty() ? null : taskAssigneeIds.get(0),
                        row.startDate(),
                        row.dueDate(),
                        row.position(),
                        row.version(),
                        row.updatedAt(),
                        labelsByTask.getOrDefault(row.id(), List.of()),
                        blockedByIds.size(),
                        !blockedByIds.isEmpty(),
                        blockedByIds,
                        taskAssigneeIds));
            }
        }

        return new BoardScheduleResponse(
                boardId,
                workspaceId,
                window.from(),
                window.to(),
                now,
                unscheduledCount,
                truncated,
                columns,
                items);
    }

    DateWindow resolveWindow(String fromRaw, String toRaw) {
        LocalDate parsedFrom = fromRaw == null ? null : parseStrictIsoDate(fromRaw, "from");
        LocalDate parsedTo = toRaw == null ? null : parseStrictIsoDate(toRaw, "to");
        LocalDate from;
        LocalDate to;
        if (parsedFrom == null && parsedTo == null) {
            YearMonth currentMonth = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC).toLocalDate());
            from = currentMonth.atDay(1);
            to = currentMonth.atEndOfMonth();
        } else if (parsedFrom != null && parsedTo == null) {
            from = parsedFrom;
            to = YearMonth.from(parsedFrom).atEndOfMonth();
        } else if (parsedFrom == null) {
            to = parsedTo;
            from = YearMonth.from(parsedTo).atDay(1);
        } else {
            from = parsedFrom;
            to = parsedTo;
        }
        if (from.isAfter(to)) {
            throw BoardApiException.badRequest("INVALID_DATE_RANGE", "from must be on or before to.");
        }
        long inclusiveDays = ChronoUnit.DAYS.between(from, to) + 1;
        if (inclusiveDays > MAX_WINDOW_DAYS) {
            throw BoardApiException.badRequest(
                    "INVALID_DATE_RANGE",
                    "Schedule window must not exceed " + MAX_WINDOW_DAYS + " days.");
        }
        return new DateWindow(from, to);
    }

    private static LocalDate parseStrictIsoDate(String raw, String paramName) {
        if (!STRICT_DATE_PATTERN.matcher(raw).matches()) {
            throw BoardApiException.badRequest(
                    "INVALID_DATE_RANGE", paramName + " must be a valid ISO date (YYYY-MM-DD).");
        }
        try {
            LocalDate date = LocalDate.parse(raw, STRICT_ISO_DATE);
            int year = date.getYear();
            if (year < 1 || year > 9999) {
                throw BoardApiException.badRequest(
                        "INVALID_DATE_RANGE", paramName + " must be between years 0001 and 9999.");
            }
            return date;
        } catch (DateTimeParseException invalid) {
            throw BoardApiException.badRequest(
                    "INVALID_DATE_RANGE", paramName + " must be a valid ISO date (YYYY-MM-DD).");
        }
    }

    private UUID requireAccessibleBoard(UUID boardId, UUID actorId) {
        if (boardId == null) {
            throw BoardApiException.notFound();
        }
        List<UUID> workspaces = jdbc.query(
                "SELECT workspace_id FROM boards WHERE id = :boardId",
                Map.of("boardId", boardId),
                (rs, rowNum) -> rs.getObject("workspace_id", UUID.class));
        if (workspaces.isEmpty()) {
            throw BoardApiException.notFound();
        }
        UUID workspaceId = workspaces.get(0);
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
        return workspaceId;
    }

    private static Integer toNullableInt(Object raw) {
        return raw == null ? null : ((Number) raw).intValue();
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static String outcomeFor(BoardApiException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordMetrics(String outcome, long startNanos) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.schedule.requests", "outcome", outcome).increment();
                Timer.builder("devflow.board.schedule.duration")
                        .tag("outcome", outcome)
                        .register(registry)
                        .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
            }
        } catch (RuntimeException ignored) {
            // Observability failure must never break schedule reads.
        }
    }

    record DateWindow(LocalDate from, LocalDate to) {}

    private record ScheduledTaskRow(
            UUID id,
            String taskKey,
            UUID columnId,
            String columnName,
            ColumnStatusCategory statusCategory,
            String title,
            TaskPriority priority,
            TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            Instant startDate,
            Instant dueDate,
            int position,
            long version,
            Instant updatedAt) {}
}
