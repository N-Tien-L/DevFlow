package io.devflow.board.internal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardActivityItem;
import io.devflow.board.api.BoardActivityPageResponse;
import io.devflow.board.api.BoardProgressColumnMetric;
import io.devflow.board.api.BoardProgressDayPoint;
import io.devflow.board.api.BoardProgressPriorityMetric;
import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskPriority;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only service serving Board Progress Dashboard metrics and privacy-safe Board/Task Activity History.
 *
 * <p>Authorization and rate limiting execute before opening a read-only database transaction so pooled
 * connections are never held during membership checks. Internal audit metadata ({@code client_ip},
 * {@code correlation_id}) is never selected or exposed.
 */
@Service
public class BoardAnalyticsService {

    static final int MIN_WINDOW_DAYS = 7;
    static final int MAX_WINDOW_DAYS = 90;
    static final int MAX_PAGE_SIZE = 50;
    static final int MAX_PAGE_INDEX = 10_000;

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final List<TaskPriority> PRIORITY_ORDER = List.of(
            TaskPriority.URGENT, TaskPriority.HIGH, TaskPriority.MEDIUM, TaskPriority.LOW);

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAnalyticsRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;
    private final MeterRegistry metrics;
    private final TransactionTemplate readTx;
    private final Clock clock;

    @Autowired
    public BoardAnalyticsService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            ObjectMapper objectMapper,
            MeterRegistry metrics,
            PlatformTransactionManager transactionManager) {
        this(jdbcTemplate, actorProvider, permissionService, rateLimiter, objectMapper, metrics,
                transactionManager, Clock.systemUTC());
    }

    BoardAnalyticsService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            ObjectMapper objectMapper,
            MeterRegistry metrics,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.clock = clock;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public BoardProgressResponse getBoardProgress(UUID boardId, int days) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validateWindowDays(days);
            BoardContext board = requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> computeBoardProgress(board, days));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("progress", outcome, start);
        }
    }

    public BoardActivityPageResponse listBoardActivity(UUID boardId, int page, int size) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validatePage(page, size);
            BoardContext board = requireAccessibleBoard(boardId, actorId);
            return readTx.execute(ignored -> queryBoardActivity(board, page, size));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("board_activity", outcome, start);
        }
    }

    public BoardActivityPageResponse listTaskActivity(UUID taskId, int page, int size) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            validatePage(page, size);
            TaskContext task = requireAccessibleTask(taskId, actorId);
            return readTx.execute(ignored -> queryTaskActivity(task, page, size));
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordMetrics("task_activity", outcome, start);
        }
    }

    BoardProgressResponse computeBoardProgressSnapshot(UUID boardId, UUID workspaceId, String boardName, int days) {
        return computeBoardProgress(new BoardContext(boardId, workspaceId, boardName), days);
    }

    private BoardProgressResponse computeBoardProgress(BoardContext board, int days) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate firstDate = today.minusDays(days - 1L);
        Instant windowStart = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant();

        List<ColumnRow> columns = jdbc.query("""
                SELECT id, name, status_category
                FROM columns
                WHERE board_id = :boardId
                ORDER BY position ASC, id ASC
                """, Map.of("boardId", board.boardId()), (rs, rowNum) -> new ColumnRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                ColumnStatusCategory.valueOf(rs.getString("status_category"))));

        Map<UUID, Long> countByColumn = new HashMap<>();
        Set<UUID> doneColumnIds = new HashSet<>();
        Set<UUID> allColumnIds = new HashSet<>();
        for (ColumnRow col : columns) {
            countByColumn.put(col.id(), 0L);
            allColumnIds.add(col.id());
            if (col.statusCategory() == ColumnStatusCategory.DONE) {
                doneColumnIds.add(col.id());
            }
        }

        Map<TaskPriority, long[]> priorityCounters = new EnumMap<>(TaskPriority.class);
        for (TaskPriority p : PRIORITY_ORDER) {
            priorityCounters.put(p, new long[2]); // [0] = total, [1] = done
        }

        Map<LocalDate, long[]> dayCounters = new LinkedHashMap<>();
        for (int i = 0; i < days; i++) {
            dayCounters.put(firstDate.plusDays(i), new long[3]); // [0]=created, [1]=completed, [2]=gitAutoMoves
        }

        List<TaskSnapshot> tasks = allColumnIds.isEmpty() ? List.of() : jdbc.query("""
                SELECT t.id, t.column_id, c.status_category, t.priority, t.assignee_id, t.due_date
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId AND NOT t.is_archived
                """, Map.of("boardId", board.boardId()), (rs, rowNum) -> new TaskSnapshot(
                rs.getObject("id", UUID.class),
                rs.getObject("column_id", UUID.class),
                ColumnStatusCategory.valueOf(rs.getString("status_category")),
                TaskPriority.valueOf(rs.getString("priority")),
                rs.getObject("assignee_id", UUID.class),
                toInstant(rs.getTimestamp("due_date"))));

        long totalTasks = 0;
        long doneTasks = 0;
        long todoTasks = 0;
        long inProgressTasks = 0;
        long inReviewTasks = 0;
        long overdueTasks = 0;
        long unassignedTasks = 0;

        for (TaskSnapshot task : tasks) {
            totalTasks++;
            countByColumn.merge(task.columnId(), 1L, Long::sum);
            boolean isDone = task.category() == ColumnStatusCategory.DONE;
            switch (task.category()) {
                case TODO -> todoTasks++;
                case IN_PROGRESS -> inProgressTasks++;
                case IN_REVIEW -> inReviewTasks++;
                case DONE -> doneTasks++;
            }
            if (!isDone) {
                if (task.dueDate() != null && task.dueDate().isBefore(now)) {
                    overdueTasks++;
                }
                if (task.assigneeId() == null) {
                    unassignedTasks++;
                }
            }
            long[] pCounts = priorityCounters.get(task.priority());
            pCounts[0]++;
            if (isDone) {
                pCounts[1]++;
            }

        }

        Set<UUID> movedIntoDoneTaskIds = new HashSet<>();
        if (!allColumnIds.isEmpty()) {
            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("workspaceId", board.workspaceId())
                    .addValue("columnIds", allColumnIds)
                    .addValue("windowStart", Timestamp.from(windowStart));

            List<MoveAuditRow> moveAudits = jdbc.query("""
                    SELECT resource_id, source_column_id, destination_column_id, cause, created_at
                    FROM board_audit_events
                    WHERE workspace_id = :workspaceId
                      AND resource_type = 'TASK'
                      AND action = 'MOVE'
                      AND created_at >= :windowStart
                      AND (source_column_id IN (:columnIds) OR destination_column_id IN (:columnIds))
                    """, params, (rs, rowNum) -> new MoveAuditRow(
                    rs.getObject("resource_id", UUID.class),
                    rs.getObject("source_column_id", UUID.class),
                    rs.getObject("destination_column_id", UUID.class),
                    rs.getString("cause"),
                    toInstant(rs.getTimestamp("created_at"))));

            for (MoveAuditRow audit : moveAudits) {
                if (audit.createdAt() == null) continue;
                LocalDate day = audit.createdAt().atZone(ZoneOffset.UTC).toLocalDate();
                long[] bucket = dayCounters.get(day);
                if (bucket == null) continue;
                boolean movedIntoDone = audit.destinationColumnId() != null
                        && doneColumnIds.contains(audit.destinationColumnId())
                        && (audit.sourceColumnId() == null || !doneColumnIds.contains(audit.sourceColumnId()));
                if (movedIntoDone) {
                    bucket[1]++;
                    if (audit.taskId() != null) {
                        movedIntoDoneTaskIds.add(audit.taskId());
                    }
                }
                if ("GIT".equals(audit.cause())) {
                    bucket[2]++;
                }
            }
        }

        // A card's archive state changes the current totals, while its creation and completion history remains.
        if (!allColumnIds.isEmpty()) {
            jdbc.query("""
                    SELECT t.id, c.status_category, t.created_at
                    FROM tasks t
                    JOIN columns c ON c.id = t.column_id
                    WHERE c.board_id = :boardId AND t.created_at >= :windowStart
                    """, Map.of("boardId", board.boardId(), "windowStart", Timestamp.from(windowStart)), rs -> {
                LocalDate createdDay = toInstant(rs.getTimestamp("created_at")).atZone(ZoneOffset.UTC).toLocalDate();
                long[] bucket = dayCounters.get(createdDay);
                if (bucket != null) {
                    bucket[0]++;
                    if ("DONE".equals(rs.getString("status_category"))
                            && !movedIntoDoneTaskIds.contains(rs.getObject("id", UUID.class))) {
                        bucket[1]++;
                    }
                }
            });
        }

        long pendingTasks = totalTasks - doneTasks;
        int completionRate = computeCompletionPercent(doneTasks, totalTasks);

        List<BoardProgressColumnMetric> columnMetrics = columns.stream()
                .map(c -> new BoardProgressColumnMetric(
                        c.id(), c.name(), c.statusCategory(), countByColumn.getOrDefault(c.id(), 0L)))
                .toList();

        List<BoardProgressPriorityMetric> priorityMetrics = PRIORITY_ORDER.stream()
                .map(p -> {
                    long[] counts = priorityCounters.get(p);
                    return new BoardProgressPriorityMetric(p, counts[0], counts[1], counts[0] - counts[1]);
                })
                .toList();

        List<BoardProgressDayPoint> dailySeries = dayCounters.entrySet().stream()
                .map(e -> new BoardProgressDayPoint(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]))
                .toList();

        return new BoardProgressResponse(
                board.boardId(),
                board.workspaceId(),
                now,
                days,
                totalTasks,
                doneTasks,
                pendingTasks,
                todoTasks,
                inProgressTasks,
                inReviewTasks,
                overdueTasks,
                unassignedTasks,
                completionRate,
                columnMetrics,
                priorityMetrics,
                dailySeries);
    }

    private BoardActivityPageResponse queryBoardActivity(BoardContext board, int page, int size) {
        Map<UUID, String> columnNames = loadColumnNames(board.boardId());
        Map<UUID, String> taskLabels = loadTaskLabels(board.boardId());
        Set<UUID> columnIds = columnNames.keySet();
        Set<UUID> taskIds = taskLabels.keySet();

        StringBuilder filter = new StringBuilder(
                "WHERE e.workspace_id = :workspaceId AND ((e.resource_type = 'BOARD' AND e.resource_id = :boardId)");
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", board.workspaceId())
                .addValue("boardId", board.boardId());

        if (!columnIds.isEmpty()) {
            filter.append(" OR (e.resource_type = 'COLUMN' AND e.resource_id IN (:columnIds))");
            filter.append(" OR (e.resource_type = 'TASK' AND (e.source_column_id IN (:columnIds) OR e.destination_column_id IN (:columnIds)))");
            params.addValue("columnIds", columnIds);
        }
        if (!taskIds.isEmpty()) {
            filter.append(" OR (e.resource_type = 'TASK' AND e.resource_id IN (:taskIds))");
            params.addValue("taskIds", taskIds);
        }
        filter.append(")");

        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM board_audit_events e " + filter, params, Long.class);
        long totalElements = total == null ? 0L : total;
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        if (totalElements == 0 || (long) page * size >= totalElements) {
            return new BoardActivityPageResponse(List.of(), page, size, totalElements, totalPages);
        }

        params.addValue("limit", size);
        params.addValue("offset", (long) page * size);
        List<BoardActivityItem> items = jdbc.query("""
                SELECT e.id, e.action, e.resource_type, e.resource_id, e.actor_id, e.cause,
                       e.changed_fields, e.source_column_id, e.destination_column_id, e.created_at, e.comment_id, e.comment_operation
                FROM board_audit_events e
                """ + filter + """
                 ORDER BY e.created_at DESC, e.id DESC
                LIMIT :limit OFFSET :offset
                """, params, (rs, rowNum) -> mapActivityRow(rs, board.name(), columnNames, taskLabels));

        return new BoardActivityPageResponse(items, page, size, totalElements, totalPages);
    }

    private BoardActivityPageResponse queryTaskActivity(TaskContext task, int page, int size) {
        Map<UUID, String> columnNames = loadColumnNames(task.boardId());
        Map<UUID, String> taskLabels = Map.of(task.taskId(), formatTaskLabel(task.taskNumber(), task.title()));

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", task.workspaceId())
                .addValue("taskId", task.taskId());

        Long total = jdbc.queryForObject("""
                SELECT count(*)
                FROM board_audit_events e
                WHERE e.workspace_id = :workspaceId
                  AND e.resource_type = 'TASK'
                  AND e.resource_id = :taskId
                """, params, Long.class);
        long totalElements = total == null ? 0L : total;
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        if (totalElements == 0 || (long) page * size >= totalElements) {
            return new BoardActivityPageResponse(List.of(), page, size, totalElements, totalPages);
        }

        params.addValue("limit", size);
        params.addValue("offset", (long) page * size);
        List<BoardActivityItem> items = jdbc.query("""
                SELECT e.id, e.action, e.resource_type, e.resource_id, e.actor_id, e.cause,
                       e.changed_fields, e.source_column_id, e.destination_column_id, e.created_at, e.comment_id, e.comment_operation
                FROM board_audit_events e
                WHERE e.workspace_id = :workspaceId
                  AND e.resource_type = 'TASK'
                  AND e.resource_id = :taskId
                ORDER BY e.created_at DESC, e.id DESC
                LIMIT :limit OFFSET :offset
                """, params, (rs, rowNum) -> mapActivityRow(rs, task.boardName(), columnNames, taskLabels));

        return new BoardActivityPageResponse(items, page, size, totalElements, totalPages);
    }

    private BoardActivityItem mapActivityRow(
            java.sql.ResultSet rs,
            String boardName,
            Map<UUID, String> columnNames,
            Map<UUID, String> taskLabels) throws java.sql.SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String action = rs.getString("action");
        String resourceType = rs.getString("resource_type");
        UUID resourceId = rs.getObject("resource_id", UUID.class);
        UUID actorId = rs.getObject("actor_id", UUID.class);
        String cause = rs.getString("cause");
        List<String> changedFields = parseChangedFields(rs.getString("changed_fields"));
        UUID sourceColumnId = rs.getObject("source_column_id", UUID.class);
        UUID destinationColumnId = rs.getObject("destination_column_id", UUID.class);
        Instant createdAt = toInstant(rs.getTimestamp("created_at"));

        String resourceLabel = switch (resourceType) {
            case "BOARD" -> boardName;
            case "COLUMN" -> columnNames.get(resourceId);
            case "TASK" -> taskLabels.get(resourceId);
            default -> null;
        };

        return new BoardActivityItem(
                id,
                action,
                resourceType,
                resourceId,
                resourceLabel,
                actorId,
                cause,
                changedFields,
                sourceColumnId,
                sourceColumnId == null ? null : columnNames.get(sourceColumnId),
                destinationColumnId,
                destinationColumnId == null ? null : columnNames.get(destinationColumnId),
                createdAt,
                rs.getObject("comment_id", UUID.class),
                rs.getString("comment_operation"));
    }

    private Map<UUID, String> loadColumnNames(UUID boardId) {
        Map<UUID, String> map = new LinkedHashMap<>();
        jdbc.query("SELECT id, name FROM columns WHERE board_id = :boardId ORDER BY position ASC, id ASC",
                Map.of("boardId", boardId), rs -> {
                    map.put(rs.getObject("id", UUID.class), rs.getString("name"));
                });
        return map;
    }

    private Map<UUID, String> loadTaskLabels(UUID boardId) {
        Map<UUID, String> map = new HashMap<>();
        jdbc.query("""
                SELECT t.id, t.task_number, t.title
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                """, Map.of("boardId", boardId), rs -> {
            Integer number = (Integer) rs.getObject("task_number");
            map.put(rs.getObject("id", UUID.class), formatTaskLabel(number, rs.getString("title")));
        });
        return map;
    }

    private BoardContext requireAccessibleBoard(UUID boardId, UUID actorId) {
        if (boardId == null) {
            throw BoardApiException.notFound();
        }
        List<BoardContext> found = jdbc.query(
                "SELECT id, workspace_id, name FROM boards WHERE id = :boardId",
                Map.of("boardId", boardId),
                (rs, n) -> new BoardContext(
                        rs.getObject("id", UUID.class),
                        rs.getObject("workspace_id", UUID.class),
                        rs.getString("name")));
        if (found.isEmpty()) {
            throw BoardApiException.notFound();
        }
        BoardContext board = found.get(0);
        if (!permissionService.isMember(actorId, board.workspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private TaskContext requireAccessibleTask(UUID taskId, UUID actorId) {
        if (taskId == null) {
            throw BoardApiException.notFound();
        }
        List<TaskContext> found = jdbc.query("""
                SELECT t.id, t.task_number, t.title, b.id AS board_id, b.workspace_id, b.name AS board_name
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                JOIN boards b ON b.id = c.board_id
                WHERE t.id = :taskId
                """, Map.of("taskId", taskId), (rs, n) -> new TaskContext(
                rs.getObject("id", UUID.class),
                (Integer) rs.getObject("task_number"),
                rs.getString("title"),
                rs.getObject("board_id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("board_name")));
        if (found.isEmpty()) {
            throw BoardApiException.notFound();
        }
        TaskContext task = found.get(0);
        if (!permissionService.isMember(actorId, task.workspaceId())) {
            throw BoardApiException.notFound();
        }
        return task;
    }

    static void validateWindowDays(int days) {
        if (days < MIN_WINDOW_DAYS || days > MAX_WINDOW_DAYS) {
            throw BoardApiException.badRequest(
                    "INVALID_WINDOW_DAYS",
                    "days must be between " + MIN_WINDOW_DAYS + " and " + MAX_WINDOW_DAYS + ".");
        }
    }

    static void validatePage(int page, int size) {
        if (page < 0 || page > MAX_PAGE_INDEX || size < 1 || size > MAX_PAGE_SIZE) {
            throw BoardApiException.badRequest(
                    "INVALID_PAGE",
                    "page must be between 0 and " + MAX_PAGE_INDEX + " and size must be 1.." + MAX_PAGE_SIZE + ".");
        }
    }

    static int computeCompletionPercent(long doneTasks, long totalTasks) {
        if (totalTasks <= 0) {
            return 0;
        }
        return (int) Math.round((doneTasks * 100.0) / totalTasks);
    }

    static String formatTaskLabel(Integer taskNumber, String title) {
        String safeTitle = title == null ? "" : title.strip();
        if (taskNumber == null) {
            return safeTitle.isEmpty() ? null : safeTitle;
        }
        String key = String.format(Locale.ROOT, "T-%03d", taskNumber);
        return safeTitle.isEmpty() ? key : key + " · " + safeTitle;
    }

    List<String> parseChangedFields(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(raw, STRING_LIST_TYPE);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (Exception ignored) {
            return List.of();
        }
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

    private void recordMetrics(String endpoint, String outcome, long startNanos) {
        try {
            metrics.counter("devflow.board.analytics.requests",
                    "endpoint", endpoint, "outcome", outcome).increment();
            Timer.builder("devflow.board.analytics.duration")
                    .tag("endpoint", endpoint)
                    .register(metrics)
                    .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Observability failure must never break read API responses.
        }
    }

    private record BoardContext(UUID boardId, UUID workspaceId, String name) {}

    private record TaskContext(UUID taskId, Integer taskNumber, String title,
                               UUID boardId, UUID workspaceId, String boardName) {}

    private record ColumnRow(UUID id, String name, ColumnStatusCategory statusCategory) {}

    private record TaskSnapshot(UUID id, UUID columnId, ColumnStatusCategory category, TaskPriority priority,
                                UUID assigneeId, Instant dueDate) {}

    private record MoveAuditRow(UUID taskId, UUID sourceColumnId, UUID destinationColumnId, String cause,
                                Instant createdAt) {}
}
