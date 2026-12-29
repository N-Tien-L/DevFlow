package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.BoardExportSnapshot.ExportCustomFieldDefinition;
import io.devflow.board.internal.BoardExportSnapshot.ExportTaskRow;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Hardened CSV and PDF board export orchestration (T-076).
 *
 * <p>Authorization and rate limiting execute before opening a 5-second read-only transaction.
 * The transaction loads a bounded snapshot (capped at {@value #MAX_EXPORT_TASKS} tasks with zero
 * N+1 queries) and closes immediately; cross-module assignee resolution and CSV/PDF byte rendering
 * execute strictly outside any database transaction (T-050 virtual-thread safe).
 */
@Service
public class BoardExportService {

    private static final Logger log = LoggerFactory.getLogger(BoardExportService.class);

    public static final int MAX_EXPORT_TASKS = 5_000;
    private static final int TASK_BATCH_CHUNK_SIZE = 1_000;

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAnalyticsRateLimiter rateLimiter;
    private final BoardAnalyticsService analyticsService;
    private final AuthApi authApi;
    private final BoardCsvExporter csvExporter;
    private final BoardPdfExporter pdfExporter;
    private final BoardCustomFieldAndExportMetrics metrics;
    private final TransactionTemplate readTx;
    private final Clock clock;

    @Autowired
    public BoardExportService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            BoardAnalyticsService analyticsService,
            AuthApi authApi,
            BoardCsvExporter csvExporter,
            BoardPdfExporter pdfExporter,
            BoardCustomFieldAndExportMetrics metrics,
            PlatformTransactionManager transactionManager) {
        this(jdbcTemplate, actorProvider, permissionService, rateLimiter, analyticsService, authApi,
                csvExporter, pdfExporter, metrics, transactionManager, Clock.systemUTC());
    }

    BoardExportService(
            JdbcTemplate jdbcTemplate,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAnalyticsRateLimiter rateLimiter,
            BoardAnalyticsService analyticsService,
            AuthApi authApi,
            BoardCsvExporter csvExporter,
            BoardPdfExporter pdfExporter,
            BoardCustomFieldAndExportMetrics metrics,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.analyticsService = analyticsService;
        this.authApi = authApi;
        this.csvExporter = csvExporter;
        this.pdfExporter = pdfExporter;
        this.metrics = metrics;
        this.clock = clock;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public ExportedDocument exportCsv(UUID boardId, int days, boolean includeArchived) {
        return export(boardId, days, includeArchived, "csv");
    }

    public ExportedDocument exportPdf(UUID boardId, int days, boolean includeArchived) {
        return export(boardId, days, includeArchived, "pdf");
    }

    private ExportedDocument export(UUID boardId, int days, boolean includeArchived, String format) {
        long startNanos = System.nanoTime();
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            rateLimiter.check(actorId);
            BoardAnalyticsService.validateWindowDays(days);
            BoardAccessRow board = requireAccessibleBoard(boardId, actorId);

            // Step 1: Bounded read-only 5s TX loads the complete detached snapshot, then releases the DB connection.
            BoardExportSnapshot snapshot = readTx.execute(
                    ignored -> loadSnapshot(board, days, includeArchived));
            if (snapshot == null) {
                throw BoardApiException.notFound();
            }

            // Step 2: Outside any DB transaction, batch-resolve assignee names in one call and render bytes.
            Map<UUID, UserSummary> assignees = resolveAssigneesOutsideTx(snapshot.tasks());
            byte[] content = "csv".equals(format)
                    ? csvExporter.render(snapshot, assignees)
                    : pdfExporter.render(snapshot, assignees);
            String slug = CsvExportSanitizer.sanitizeFilenameSlug(snapshot.boardName());
            String filename = "board-" + slug + "." + format;

            log.info("Board export completed correlationId={} boardId={} format={} tasks={} truncated={} bytes={}",
                    BoardRequestContext.correlationId(), boardId, format,
                    snapshot.tasks().size(), snapshot.truncated(), content.length);
            return new ExportedDocument(filename, content);
        } catch (BoardApiException exception) {
            outcome = outcomeFor(exception);
            throw exception;
        } catch (RuntimeException exception) {
            outcome = "error";
            throw exception;
        } finally {
            metrics.recordExport(format, outcome, System.nanoTime() - startNanos);
        }
    }

    private BoardExportSnapshot loadSnapshot(BoardAccessRow board, int days, boolean includeArchived) {
        Instant exportedAt = clock.instant();
        BoardProgressResponse progress = analyticsService.computeBoardProgressSnapshot(
                board.boardId(), board.workspaceId(), board.name(), days);

        List<ExportCustomFieldDefinition> customFields = jdbc.query("""
                SELECT id, name, field_type, position
                FROM board_custom_fields
                WHERE board_id = :boardId
                ORDER BY position ASC, id ASC
                """, Map.of("boardId", board.boardId()), (rs, rowNum) -> new ExportCustomFieldDefinition(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                CustomFieldType.valueOf(rs.getString("field_type")),
                rs.getInt("position")));

        Map<UUID, CustomFieldType> fieldTypesById = new HashMap<>(customFields.size());
        for (ExportCustomFieldDefinition field : customFields) {
            fieldTypesById.put(field.id(), field.fieldType());
        }

        String archiveClause = includeArchived ? "" : " AND NOT t.is_archived";
        List<RawTaskRow> rawTasks = jdbc.query("""
                SELECT t.id, t.task_number, t.title, c.name AS column_name, c.status_category,
                       t.priority, t.issue_type, t.story_points, t.assignee_id, t.due_date,
                       t.is_archived, t.created_at, t.updated_at
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                WHERE c.board_id = :boardId
                """ + archiveClause + """
                 ORDER BY c.position ASC, c.id ASC, t.position ASC, t.id ASC
                LIMIT :limit
                """,
                Map.of("boardId", board.boardId(), "limit", MAX_EXPORT_TASKS + 1),
                (rs, rowNum) -> new RawTaskRow(
                        rs.getObject("id", UUID.class),
                        (Integer) rs.getObject("task_number"),
                        rs.getString("title"),
                        rs.getString("column_name"),
                        ColumnStatusCategory.valueOf(rs.getString("status_category")),
                        TaskPriority.valueOf(rs.getString("priority")),
                        TaskIssueType.valueOf(rs.getString("issue_type")),
                        (Integer) rs.getObject("story_points"),
                        rs.getObject("assignee_id", UUID.class),
                        toInstant(rs.getTimestamp("due_date")),
                        rs.getBoolean("is_archived"),
                        toInstant(rs.getTimestamp("created_at")),
                        toInstant(rs.getTimestamp("updated_at"))));

        boolean truncated = rawTasks.size() > MAX_EXPORT_TASKS;
        int limit = truncated ? MAX_EXPORT_TASKS : rawTasks.size();
        List<UUID> exportedTaskIds = new ArrayList<>(limit);
        for (int index = 0; index < limit; index++) {
            exportedTaskIds.add(rawTasks.get(index).id());
        }

        // Batch-load assignees, labels, and custom field values strictly for the bounded exported task IDs in chunks of 1,000.
        Map<UUID, List<UUID>> assigneesByTaskId = new HashMap<>();
        Map<UUID, List<String>> labelsByTaskId = new HashMap<>();
        Map<UUID, Map<UUID, String>> customValuesByTaskId = new HashMap<>();
        if (!exportedTaskIds.isEmpty()) {
            for (int start = 0; start < exportedTaskIds.size(); start += TASK_BATCH_CHUNK_SIZE) {
                List<UUID> chunk = exportedTaskIds.subList(
                        start, Math.min(start + TASK_BATCH_CHUNK_SIZE, exportedTaskIds.size()));

                jdbc.query("""
                        SELECT ta.task_id, ta.user_id
                        FROM task_assignees ta
                        WHERE ta.task_id IN (:taskIds)
                        ORDER BY ta.task_id ASC, ta.position ASC, ta.assigned_at ASC, ta.user_id ASC
                        """, Map.of("taskIds", chunk), rs -> {
                    UUID taskId = rs.getObject("task_id", UUID.class);
                    assigneesByTaskId.computeIfAbsent(taskId, ignored -> new ArrayList<>())
                            .add(rs.getObject("user_id", UUID.class));
                });

                jdbc.query("""
                        SELECT m.task_id, l.name
                        FROM task_tag_mappings m
                        JOIN task_tags l ON l.id = m.tag_id
                        WHERE l.board_id = :boardId AND m.task_id IN (:taskIds)
                        ORDER BY l.name ASC, l.id ASC
                        """, Map.of("boardId", board.boardId(), "taskIds", chunk), rs -> {
                    UUID taskId = rs.getObject("task_id", UUID.class);
                    labelsByTaskId.computeIfAbsent(taskId, ignored -> new ArrayList<>()).add(rs.getString("name"));
                });

                if (!customFields.isEmpty()) {
                    jdbc.query("""
                            SELECT v.task_id, v.field_id, v.text_value, v.number_value, v.select_value, v.date_value
                            FROM task_custom_field_values v
                            WHERE v.task_id IN (:taskIds)
                            """, Map.of("taskIds", chunk), rs -> {
                        UUID taskId = rs.getObject("task_id", UUID.class);
                        UUID fieldId = rs.getObject("field_id", UUID.class);
                        CustomFieldType fieldType = fieldTypesById.get(fieldId);
                        if (fieldType == null) {
                            return;
                        }
                        String formatted = formatCustomFieldValue(
                                fieldType,
                                rs.getString("text_value"),
                                rs.getBigDecimal("number_value"),
                                rs.getString("select_value"),
                                rs.getObject("date_value", LocalDate.class));
                        if (formatted != null) {
                            customValuesByTaskId
                                    .computeIfAbsent(taskId, ignored -> new HashMap<>())
                                    .put(fieldId, formatted);
                        }
                    });
                }
            }
        }

        List<ExportTaskRow> tasks = new ArrayList<>(limit);
        for (int index = 0; index < limit; index++) {
            RawTaskRow row = rawTasks.get(index);
            String taskKey = row.taskNumber() == null
                    ? null
                    : String.format(Locale.ROOT, "T-%03d", row.taskNumber());
            List<UUID> taskAssigneeIds = TaskAssigneeReader.resolveWithFallback(
                    row.id(), row.assigneeId(), assigneesByTaskId);
            tasks.add(new ExportTaskRow(
                    row.id(),
                    taskKey,
                    row.title(),
                    row.columnName(),
                    row.statusCategory(),
                    row.priority(),
                    row.issueType(),
                    row.storyPoints(),
                    taskAssigneeIds.isEmpty() ? null : taskAssigneeIds.get(0),
                    row.dueDate(),
                    row.archived(),
                    row.createdAt(),
                    row.updatedAt(),
                    List.copyOf(labelsByTaskId.getOrDefault(row.id(), List.of())),
                    Map.copyOf(customValuesByTaskId.getOrDefault(row.id(), Map.of())),
                    taskAssigneeIds));
        }

        return new BoardExportSnapshot(
                board.boardId(),
                board.workspaceId(),
                board.name(),
                board.archived(),
                exportedAt,
                days,
                includeArchived,
                truncated,
                MAX_EXPORT_TASKS,
                progress,
                List.copyOf(customFields),
                List.copyOf(tasks));
    }

    private Map<UUID, UserSummary> resolveAssigneesOutsideTx(List<ExportTaskRow> tasks) {
        Set<UUID> assigneeIds = new LinkedHashSet<>();
        for (ExportTaskRow task : tasks) {
            assigneeIds.addAll(task.assigneeIds());
        }
        if (assigneeIds.isEmpty()) {
            return Map.of();
        }
        try {
            Map<UUID, UserSummary> resolved = authApi.findUsers(assigneeIds);
            return resolved == null ? Map.of() : resolved;
        } catch (RuntimeException exception) {
            log.warn("Could not resolve assignee names for board export correlationId={} exceptionType={}",
                    BoardRequestContext.correlationId(), exception.getClass().getSimpleName());
            return Map.of();
        }
    }

    private BoardAccessRow requireAccessibleBoard(UUID boardId, UUID actorId) {
        if (boardId == null) {
            throw BoardApiException.notFound();
        }
        List<BoardAccessRow> found = jdbc.query(
                "SELECT id, workspace_id, name, is_archived FROM boards WHERE id = :boardId",
                Map.of("boardId", boardId),
                (rs, rowNum) -> new BoardAccessRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("workspace_id", UUID.class),
                        rs.getString("name"),
                        rs.getBoolean("is_archived")));
        if (found.isEmpty()) {
            throw BoardApiException.notFound();
        }
        BoardAccessRow board = found.get(0);
        if (!permissionService.isMember(actorId, board.workspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private static String formatCustomFieldValue(
            CustomFieldType fieldType,
            String textValue,
            BigDecimal numberValue,
            String selectValue,
            LocalDate dateValue) {
        return switch (fieldType) {
            case TEXT -> textValue;
            case NUMBER -> {
                BigDecimal normalized = BoardCustomFieldService.normalizeNumberForDisplay(numberValue);
                yield normalized == null ? null : normalized.toPlainString();
            }
            case SELECT -> selectValue;
            case DATE -> dateValue == null ? null : dateValue.toString();
        };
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

    public record ExportedDocument(String filename, byte[] content) {
    }

    private record BoardAccessRow(UUID boardId, UUID workspaceId, String name, boolean archived) {
    }

    private record RawTaskRow(
            UUID id,
            Integer taskNumber,
            String title,
            String columnName,
            ColumnStatusCategory statusCategory,
            TaskPriority priority,
            TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            Instant dueDate,
            boolean archived,
            Instant createdAt,
            Instant updatedAt) {
    }
}
