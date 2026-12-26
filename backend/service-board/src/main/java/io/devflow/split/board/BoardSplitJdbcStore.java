package io.devflow.split.board;

import io.devflow.auth.api.AuthApi;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardTransactionPhase;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * JDBC persistence adapter for {@code service-board} operating against {@code V51__board_baseline.sql}
 * ({@code boards}, {@code columns}, {@code tasks}, {@code task_assignees}, {@code board_task_key_counters}).
 *
 * <p>Wraps every write transaction inside {@link WriteTransactionNetworkGuard} so any accidental
 * synchronous cross-service call inside a write fails immediately.
 */
public final class BoardSplitJdbcStore implements BoardOperationStore {

    public static final String CODE_NOT_FOUND = "RESOURCE_NOT_FOUND";
    public static final String CODE_OPTIMISTIC_CONFLICT = "OPTIMISTIC_CONFLICT";
    public static final String CODE_ASSIGNEE_NOT_MEMBER = "ASSIGNEE_NOT_WORKSPACE_MEMBER";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate writeTx;
    private final JdbcSplitTransportStore transportStore;
    private final AuthApi authApi;

    public BoardSplitJdbcStore(DataSource dataSource) {
        this(dataSource, null);
    }

    public BoardSplitJdbcStore(DataSource dataSource, AuthApi authApi) {
        Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.jdbc = new JdbcTemplate(dataSource);
        this.writeTx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.transportStore = new JdbcSplitTransportStore(dataSource, System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
        this.authApi = authApi;
    }

    public void createBoard(UUID boardId, UUID workspaceId, String name) {
        Objects.requireNonNull(boardId, "boardId must not be null");
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        jdbc.update(
                "INSERT INTO public.boards (id, workspace_id, name, is_archived) VALUES (?, ?, ?, false)",
                boardId, workspaceId, name
        );
    }

    public void createColumn(UUID columnId, UUID boardId, String name, int position, String statusCategory) {
        Objects.requireNonNull(columnId, "columnId must not be null");
        Objects.requireNonNull(boardId, "boardId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(statusCategory, "statusCategory must not be null");
        jdbc.update(
                """
                INSERT INTO public.columns (id, board_id, name, "position", status_category)
                VALUES (?, ?, ?, ?, ?)
                """,
                columnId, boardId, name, position, statusCategory
        );
    }

    @Override
    public BoardActionOutcome createTask(
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            List<UUID> assigneeIds,
            List<BoardTransactionPhase> observedPhases
    ) {
        List<UUID> orderedAssignees = distinctNonNull(assigneeIds);
        if (!assigneesAreWorkspaceMembers(authApi, workspaceId, orderedAssignees)) {
            return new BoardActionOutcome(false, 403, CODE_ASSIGNEE_NOT_MEMBER, null, 0L, observedPhases, false);
        }
        UUID taskId = UUID.randomUUID();
        boolean[] networkViolation = {false};
        boolean[] committed = {false};

        BoardActionOutcome outcome = writeTx.execute(status -> {
            try (WriteTransactionNetworkGuard.Scope guard = WriteTransactionNetworkGuard.enterWriteTransaction()) {
                observedPhases.add(BoardTransactionPhase.LOCAL_TX_BEGIN);

                Integer owned = jdbc.queryForObject(
                        """
                        SELECT COUNT(*)
                        FROM public.columns c
                        JOIN public.boards b ON b.id = c.board_id
                        WHERE c.id = ? AND b.id = ? AND b.workspace_id = ? AND b.is_archived = false
                        """,
                        Integer.class,
                        columnId, boardId, workspaceId
                );
                if (owned == null || owned == 0) {
                    networkViolation[0] = guard.networkCallAttempted();
                    status.setRollbackOnly();
                    observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                    return new BoardActionOutcome(false, 404, CODE_NOT_FOUND, null, 0L,
                            observedPhases, networkViolation[0]);
                }

                Integer nextPos = jdbc.queryForObject(
                        """
                        SELECT COALESCE(MAX("position") + 1, 0)
                        FROM public.tasks
                        WHERE column_id = ?
                        """,
                        Integer.class,
                        columnId
                );
                int position = nextPos == null ? 0 : nextPos;
                UUID primaryAssignee = orderedAssignees.isEmpty() ? null : orderedAssignees.get(0);

                jdbc.update(
                        """
                        INSERT INTO public.tasks (id, column_id, title, "position", priority, assignee_id, version, is_archived)
                        VALUES (?, ?, ?, ?, 'MEDIUM', ?, 1, false)
                        """,
                        taskId, columnId, title, position, primaryAssignee
                );

                for (int i = 0; i < orderedAssignees.size(); i++) {
                    jdbc.update(
                            """
                            INSERT INTO public.task_assignees (task_id, user_id, "position")
                            VALUES (?, ?, ?)
                            """,
                            taskId, orderedAssignees.get(i), i
                    );
                }

                // Unified atomic outbox enqueue in the exact same Board write transaction (T-085 6.3)
                UUID corrId = UUID.randomUUID();
                Instant now = Instant.now();
                String createdPayload = "{\"taskId\":\"" + taskId
                        + "\",\"boardId\":\"" + boardId
                        + "\",\"columnId\":\"" + columnId + "\"}";
                jdbc.execute((ConnectionCallback<Void>) conn -> {
                    transportStore.enqueueInTransaction(
                            conn, "board", "task.created", workspaceId, taskId, corrId, corrId, createdPayload, now);
                    for (UUID assignee : orderedAssignees) {
                        String assignedPayload = "{\"taskId\":\"" + taskId + "\",\"assigneeId\":\"" + assignee + "\"}";
                        transportStore.enqueueInTransaction(
                                conn, "board", "task.assigned", workspaceId, taskId, corrId, corrId, assignedPayload, now);
                    }
                    return null;
                });

                networkViolation[0] = guard.networkCallAttempted();
                committed[0] = true;
                return null;
            }
        });

        if (!committed[0]) {
            return outcome;
        }
        observedPhases.add(BoardTransactionPhase.LOCAL_TX_COMMIT);
        return new BoardActionOutcome(true, 201, null, taskId, 1L, observedPhases, networkViolation[0]);
    }

    @Override
    public BoardActionOutcome listBoardTasks(
            UUID workspaceId,
            UUID boardId,
            List<BoardTransactionPhase> observedPhases
    ) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.boards WHERE id = ? AND workspace_id = ? AND is_archived = false",
                Integer.class,
                boardId, workspaceId
        );
        if (owned == null || owned == 0) {
            return new BoardActionOutcome(false, 404, CODE_NOT_FOUND, null, 0L, observedPhases, false);
        }
        return new BoardActionOutcome(true, 200, null, boardId, 0L, observedPhases, false);
    }

    public Optional<List<BoardTaskRecord>> fetchBoardTasks(UUID workspaceId, UUID boardId) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM public.boards WHERE id = ? AND workspace_id = ? AND is_archived = false",
                Integer.class,
                boardId, workspaceId
        );
        if (owned == null || owned == 0) {
            return Optional.empty();
        }
        List<BoardTaskRow> rows = jdbc.query(
                """
                SELECT t.id, b.workspace_id, b.id AS board_id, t.column_id, t.title,
                       t.version, t."position", t.task_number
                FROM public.tasks t
                JOIN public.columns c ON c.id = t.column_id
                JOIN public.boards b ON b.id = c.board_id
                WHERE b.id = ? AND b.workspace_id = ? AND b.is_archived = false AND t.is_archived = false
                ORDER BY c."position", t."position", t.created_at, t.id
                """,
                this::mapTaskRow,
                boardId, workspaceId
        );
        Map<UUID, List<UUID>> assigneesByTask = loadAssigneesForBoard(workspaceId, boardId);
        List<BoardTaskRecord> result = new ArrayList<>(rows.size());
        for (BoardTaskRow row : rows) {
            result.add(new BoardTaskRecord(
                    row.id,
                    row.workspaceId,
                    row.boardId,
                    row.columnId,
                    row.title,
                    assigneesByTask.getOrDefault(row.id, List.of()),
                    row.version,
                    row.position,
                    row.taskNumber
            ));
        }
        return Optional.of(List.copyOf(result));
    }

    @Override
    public BoardActionOutcome moveTask(
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion,
            List<BoardTransactionPhase> observedPhases
    ) {
        boolean[] networkViolation = {false};
        boolean[] committed = {false};

        BoardActionOutcome outcome = writeTx.execute(status -> {
            try (WriteTransactionNetworkGuard.Scope guard = WriteTransactionNetworkGuard.enterWriteTransaction()) {
                observedPhases.add(BoardTransactionPhase.LOCAL_TX_BEGIN);

                List<TaskScope> found = jdbc.query(
                        """
                        SELECT b.workspace_id, b.id AS board_id, t.version
                        FROM public.tasks t
                        JOIN public.columns c ON c.id = t.column_id
                        JOIN public.boards b ON b.id = c.board_id
                        WHERE t.id = ? AND t.is_archived = false AND b.is_archived = false
                        """,
                        (rs, rowNum) -> new TaskScope(
                                rs.getObject("workspace_id", UUID.class),
                                rs.getObject("board_id", UUID.class),
                                rs.getLong("version")
                        ),
                        taskId
                );

                if (found.isEmpty() || !found.get(0).workspaceId.equals(workspaceId)) {
                    networkViolation[0] = guard.networkCallAttempted();
                    status.setRollbackOnly();
                    observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                    return new BoardActionOutcome(false, 404, CODE_NOT_FOUND, null, 0L,
                            observedPhases, networkViolation[0]);
                }

                UUID boardId = found.get(0).boardId;
                Integer targetOwned = jdbc.queryForObject(
                        """
                        SELECT COUNT(*)
                        FROM public.columns c
                        JOIN public.boards b ON b.id = c.board_id
                        WHERE c.id = ? AND b.id = ? AND b.workspace_id = ? AND b.is_archived = false
                        """,
                        Integer.class,
                        targetColumnId, boardId, workspaceId
                );
                if (targetOwned == null || targetOwned == 0) {
                    networkViolation[0] = guard.networkCallAttempted();
                    status.setRollbackOnly();
                    observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                    return new BoardActionOutcome(false, 404, CODE_NOT_FOUND, null, 0L,
                            observedPhases, networkViolation[0]);
                }

                int updated = jdbc.update(
                        """
                        UPDATE public.tasks
                        SET column_id = ?, version = version + 1, updated_at = CURRENT_TIMESTAMP
                        WHERE id = ? AND version = ?
                        """,
                        targetColumnId, taskId, expectedVersion
                );
                networkViolation[0] = guard.networkCallAttempted();
                if (updated == 0) {
                    status.setRollbackOnly();
                    observedPhases.add(BoardTransactionPhase.LOCAL_TX_ROLLBACK);
                    return new BoardActionOutcome(false, 409, CODE_OPTIMISTIC_CONFLICT, taskId,
                            found.get(0).version, observedPhases, networkViolation[0]);
                }

                // Unified atomic outbox enqueue in the exact same Board move transaction (T-085 6.3)
                UUID corrId = UUID.randomUUID();
                Instant now = Instant.now();
                String movedPayload = "{\"taskId\":\"" + taskId
                        + "\",\"boardId\":\"" + boardId
                        + "\",\"targetColumnId\":\"" + targetColumnId
                        + "\",\"version\":" + (expectedVersion + 1) + "}";
                jdbc.execute((ConnectionCallback<Void>) conn -> {
                    transportStore.enqueueInTransaction(
                            conn, "board", "task.status_changed", workspaceId, taskId, corrId, corrId, movedPayload, now);
                    return null;
                });

                committed[0] = true;
                return null;
            }
        });

        if (!committed[0]) {
            return outcome;
        }
        observedPhases.add(BoardTransactionPhase.LOCAL_TX_COMMIT);
        return new BoardActionOutcome(true, 200, null, taskId, expectedVersion + 1,
                observedPhases, networkViolation[0]);
    }

    /**
     * Exposes a hook to execute a callback inside a real Board write transaction for guard verification.
     */
    public void runInsideWriteTransaction(Runnable action) {
        Objects.requireNonNull(action, "action must not be null");
        writeTx.executeWithoutResult(status -> {
            try (WriteTransactionNetworkGuard.Scope ignored = WriteTransactionNetworkGuard.enterWriteTransaction()) {
                action.run();
            }
        });
    }

    public int countTasksInBoard(UUID boardId) {
        Integer count = jdbc.queryForObject(
                """
                SELECT COUNT(*)
                FROM public.tasks t
                JOIN public.columns c ON c.id = t.column_id
                WHERE c.board_id = ?
                """,
                Integer.class,
                boardId
        );
        return count == null ? 0 : count;
    }

    public int currentWorkspaceTaskKeyCounter(UUID workspaceId) {
        Integer counter = jdbc.queryForObject(
                "SELECT last_number FROM public.board_task_key_counters WHERE workspace_id = ?",
                Integer.class,
                workspaceId
        );
        return counter == null ? 0 : counter;
    }

    private Map<UUID, List<UUID>> loadAssigneesForBoard(UUID workspaceId, UUID boardId) {
        Map<UUID, List<UUID>> map = new LinkedHashMap<>();
        jdbc.query(
                """
                SELECT ta.task_id, ta.user_id
                FROM public.task_assignees ta
                JOIN public.tasks t ON t.id = ta.task_id
                JOIN public.columns c ON c.id = t.column_id
                JOIN public.boards b ON b.id = c.board_id
                WHERE b.id = ? AND b.workspace_id = ?
                ORDER BY ta.task_id, ta."position"
                """,
                rs -> {
                    UUID taskId = rs.getObject("task_id", UUID.class);
                    UUID userId = rs.getObject("user_id", UUID.class);
                    map.computeIfAbsent(taskId, ignored -> new ArrayList<>()).add(userId);
                },
                boardId, workspaceId
        );
        return map;
    }

    private BoardTaskRow mapTaskRow(ResultSet rs, int rowNum) throws SQLException {
        return new BoardTaskRow(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("board_id", UUID.class),
                rs.getObject("column_id", UUID.class),
                rs.getString("title"),
                rs.getLong("version"),
                rs.getInt("position"),
                rs.getInt("task_number")
        );
    }

    static boolean assigneesAreWorkspaceMembers(AuthApi authApi, UUID workspaceId, List<UUID> assigneeIds) {
        return assigneeIds.stream().allMatch(assignee -> authApi != null
                && authApi.isWorkspaceMember(assignee, workspaceId));
    }

    static List<UUID> distinctNonNull(List<UUID> assigneeIds) {
        if (assigneeIds == null || assigneeIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> ordered = new LinkedHashSet<>();
        for (UUID id : assigneeIds) {
            if (id != null) {
                ordered.add(id);
            }
        }
        return List.copyOf(ordered);
    }

    private record TaskScope(UUID workspaceId, UUID boardId, long version) {
    }

    private record BoardTaskRow(
            UUID id,
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            long version,
            int position,
            int taskNumber
    ) {
    }
}
