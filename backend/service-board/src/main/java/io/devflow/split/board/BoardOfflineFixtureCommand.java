package io.devflow.split.board;

import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.4: Offline owner-local fixture command for Board (design.md §6).
 *
 * <p>Creates workspace A board, TODO/IN_PROGRESS/IN_REVIEW/DONE columns, and an assigned TODO task
 * using normal DB constraints and V15 key allocation (T-001, matching {@code T-\d{3,4}}) WITHOUT
 * emitting any business outbox rows or broker messages. Idempotent across interrupted reruns.
 */
public final class BoardOfflineFixtureCommand {

    public static final Pattern TASK_KEY_PATTERN = Pattern.compile("^T-\\d{3,4}$");

    private final DataSource boardDataSource;

    public record BoardFixtureResult(
            UUID boardId,
            UUID todoColumnId,
            UUID inProgressColumnId,
            UUID inReviewColumnId,
            UUID doneColumnId,
            UUID taskId,
            String taskKey) {
    }

    public BoardOfflineFixtureCommand(DataSource boardDataSource) {
        this.boardDataSource = boardDataSource;
    }

    public BoardFixtureResult execute(
            FixtureRunRequest request,
            UUID workspaceId,
            UUID assigneeId) throws SQLException {
        validateRequest(request);
        String env = request.environment().name();
        String ver = request.fixtureVersion();
        String op = request.operatorId();

        UUID boardId = ensureBoard(env, ver, op, workspaceId);
        if ("board".equals(request.interruptAfterStep())) {
            throw new IllegalStateException("Simulated interruption after board commit");
        }

        UUID todoCol = ensureColumn(env, ver, op, boardId, "col:TODO", "TODO", 0, "TODO");
        UUID inProgCol = ensureColumn(env, ver, op, boardId, "col:IN_PROGRESS", "IN_PROGRESS", 1, "IN_PROGRESS");
        UUID inRevCol = ensureColumn(env, ver, op, boardId, "col:IN_REVIEW", "IN_REVIEW", 2, "IN_REVIEW");
        UUID doneCol = ensureColumn(env, ver, op, boardId, "col:DONE", "DONE", 3, "DONE");
        if ("columns".equals(request.interruptAfterStep())) {
            throw new IllegalStateException("Simulated interruption after columns commit");
        }

        TaskCreated task = ensureTask(env, ver, op, todoCol, assigneeId);
        if (!TASK_KEY_PATTERN.matcher(task.taskKey()).matches()) {
            throw new IllegalStateException("Allocated task key did not match T-\\d{3,4}: " + task.taskKey());
        }
        return new BoardFixtureResult(boardId, todoCol, inProgCol, inRevCol, doneCol, task.taskId(), task.taskKey());
    }

    private record TaskCreated(UUID taskId, String taskKey) {
    }

    private UUID ensureBoard(String env, String ver, String op, UUID workspaceId) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                UUID existing = findIdempotencyId(conn, env, ver, "board:workspaceA");
                if (existing != null) {
                    try (PreparedStatement check = conn.prepareStatement(
                            "SELECT workspace_id FROM boards WHERE id = ?")) {
                        check.setObject(1, existing);
                        try (ResultSet rs = check.executeQuery()) {
                            if (!rs.next() || !workspaceId.equals(rs.getObject(1, UUID.class))) {
                                throw new IllegalStateException("Fixture ownership conflict detected on board " + existing);
                            }
                        }
                    }
                    conn.commit();
                    return existing;
                }
                UUID boardId;
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO boards (name, workspace_id) VALUES ('Demo Board', ?) RETURNING id")) {
                    ps.setObject(1, workspaceId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        boardId = rs.getObject(1, UUID.class);
                    }
                }
                recordIdempotency(conn, env, ver, "board:workspaceA", boardId, null, op);
                conn.commit();
                return boardId;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private UUID ensureColumn(
            String env, String ver, String op, UUID boardId,
            String logicalKey, String name, int pos, String category) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                UUID existing = findIdempotencyId(conn, env, ver, logicalKey);
                if (existing != null) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT 1 FROM columns WHERE id = ? AND board_id = ? FOR SHARE")) {
                        ps.setObject(1, existing);
                        ps.setObject(2, boardId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw new IllegalStateException("Fixture ownership conflict detected on column " + existing);
                            }
                        }
                    }
                    conn.commit();
                    return existing;
                }
                UUID colId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO columns (board_id, name, position, status_category)
                        VALUES (?, ?, ?, ?) RETURNING id
                        """)) {
                    ps.setObject(1, boardId);
                    ps.setString(2, name);
                    ps.setInt(3, pos);
                    ps.setString(4, category);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        colId = rs.getObject(1, UUID.class);
                    }
                }
                recordIdempotency(conn, env, ver, logicalKey, colId, name, op);
                conn.commit();
                return colId;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private TaskCreated ensureTask(String env, String ver, String op, UUID todoColId, UUID assigneeId)
            throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT i.resource_id, i.resource_key, t.task_number
                        FROM split_fixture_idempotency i
                        LEFT JOIN tasks t ON t.id = i.resource_id AND t.column_id = ?
                        WHERE i.environment = ? AND i.fixture_version = ? AND i.logical_key = 'task:seed-1'
                        """)) {
                    ps.setObject(1, todoColId);
                    ps.setString(2, env);
                    ps.setString(3, ver);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            UUID existing = rs.getObject(1, UUID.class);
                            String recordedKey = rs.getString(2);
                            int taskNumber = rs.getInt(3);
                            if (rs.wasNull() || !taskKey(taskNumber).equals(recordedKey)) {
                                throw new IllegalStateException("Fixture ownership or task key conflict detected on task " + existing);
                            }
                            conn.commit();
                            return new TaskCreated(existing, recordedKey);
                        }
                    }
                }
                UUID taskId;
                int taskNumber;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO tasks (column_id, title, "position", assignee_id)
                        VALUES (?, 'Demo CI triage task', 0, ?)
                        RETURNING id, task_number
                        """)) {
                    ps.setObject(1, todoColId);
                    ps.setObject(2, assigneeId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        taskId = rs.getObject(1, UUID.class);
                        taskNumber = rs.getInt(2);
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_assignees (task_id, user_id, position)
                        VALUES (?, ?, 0)
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, assigneeId);
                    ps.executeUpdate();
                }
                String key = taskKey(taskNumber);
                recordIdempotency(conn, env, ver, "task:seed-1", taskId, key, op);
                conn.commit();
                return new TaskCreated(taskId, key);
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private static String taskKey(int taskNumber) {
        return String.format(Locale.ROOT, "T-%03d", taskNumber);
    }

    private static UUID findIdempotencyId(Connection conn, String env, String ver, String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT resource_id FROM split_fixture_idempotency
                WHERE environment = ? AND fixture_version = ? AND logical_key = ?
                """)) {
            ps.setString(1, env);
            ps.setString(2, ver);
            ps.setString(3, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getObject(1, UUID.class) : null;
            }
        }
    }

    private static void recordIdempotency(
            Connection conn, String env, String ver, String key, UUID resourceId, String resourceKey, String op)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_fixture_idempotency (
                    environment, fixture_version, logical_key, resource_id, resource_key, operator_id
                ) VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, env);
            ps.setString(2, ver);
            ps.setString(3, key);
            ps.setObject(4, resourceId);
            ps.setString(5, resourceKey);
            ps.setString(6, op);
            ps.executeUpdate();
        }
    }

    private static void validateRequest(FixtureRunRequest req) {
        if (req == null || !req.environment().isAllowedForFixtures()) {
            throw new IllegalStateException("Fixture refused: environment not allowed");
        }
        if (req.invocationMode() != FixtureInvocationMode.OFFLINE_OPERATOR_CLI) {
            throw new IllegalStateException("Fixture refused: only OFFLINE_OPERATOR_CLI is permitted");
        }
        if (req.clientSuppressionFlagPresent()) {
            throw new IllegalStateException("Fixture refused: client suppression flag is forbidden");
        }
        if (req.targetIdentifier().isBlank() || !req.allowlistedTargets().contains(req.targetIdentifier())) {
            throw new IllegalStateException("Fixture refused: target not in allowlist");
        }
        if (req.operatorId().isBlank() || req.fixtureVersion().isBlank()) {
            throw new IllegalArgumentException("Fixture refused: operatorId and fixtureVersion are required");
        }
    }
}
