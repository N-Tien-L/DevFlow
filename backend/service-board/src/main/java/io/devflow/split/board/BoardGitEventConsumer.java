package io.devflow.split.board;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.TransportBrokerAcl;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * T-085 D5 Task 7.1/7.2: Durable Board consumer for GitCI events ({@code git.commit_linked},
 * {@code git.pr_opened}, {@code git.pr_merged}) delivered via RabbitMQ.
 *
 * <p>Enforces:
 * - {@link TransportBrokerAcl} producer/destination/schema validation
 * - Idempotency via {@code split_transport_receipts} AND {@code board_git_event_receipts}
 * - Forward-only Git transitions (TODO -> IN_PROGRESS -> IN_REVIEW -> DONE)
 * - Stale PR guard (never regress DONE -> IN_REVIEW on stale {@code git.pr_opened})
 * - Manual status override guard (never regress when {@code last_manual_status_changed_at >= occurredAt})
 * - Archived task/board guard and strict workspace isolation
 * - Atomic emission of {@code task.status_changed} into Board's outbox in the same transaction
 */
public final class BoardGitEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(BoardGitEventConsumer.class);
    private static final String CONSUMER = "board";
    private static final List<BoardRefreshTarget> REFRESH =
            List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /** Runs a delivery and the automation rules of the moves it makes. */
    public interface Automation {
        /** Everything the delivery writes, and everything {@link #moved} adds, commits before this returns. */
        ConsumerDeliveryOutcome deliver(SplitEventEnvelope event, Delivery delivery) throws SQLException;

        void moved(BoardMutationMessage move);
    }

    public interface Delivery {
        ConsumerDeliveryOutcome run() throws SQLException;
    }

    private static final Automation NO_RULES = new Automation() {
        @Override
        public ConsumerDeliveryOutcome deliver(SplitEventEnvelope event, Delivery delivery) throws SQLException {
            return delivery.run();
        }

        @Override
        public void moved(BoardMutationMessage move) {
            // This consumer runs without the Board beans.
        }
    };

    private final DataSource boardDataSource;
    private final JdbcSplitTransportStore transportStore;
    private final Consumer<BoardMutationMessage> hints;
    private final Automation automation;
    private final int maxTasksPerColumn;

    public BoardGitEventConsumer(DataSource boardDataSource, JdbcSplitTransportStore transportStore) {
        this(boardDataSource, transportStore, hint -> {});
    }

    /** {@code hints} receives one live-view hint for every event that this consumer accepted, after its commit. */
    public BoardGitEventConsumer(DataSource boardDataSource, JdbcSplitTransportStore transportStore,
            Consumer<BoardMutationMessage> hints) {
        this(boardDataSource, transportStore, hints, NO_RULES, 1000);
    }

    /**
     * With {@code automation}, {@code transportStore} must join the transaction that it opens.
     * {@code maxTasksPerColumn} is the limit of the REST writes, {@code devflow.board.tasks.max-per-column}.
     */
    public BoardGitEventConsumer(DataSource boardDataSource, JdbcSplitTransportStore transportStore,
            Consumer<BoardMutationMessage> hints, Automation automation, int maxTasksPerColumn) {
        this.boardDataSource = boardDataSource;
        this.transportStore = transportStore;
        this.hints = hints;
        this.automation = automation;
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        String type = envelope.eventType();
        if (!"git.commit_linked".equals(type) && !"git.pr_opened".equals(type) && !"git.pr_merged".equals(type)) {
            return null;
        }
        if (!TransportBrokerAcl.isConsumeAuthorized(CONSUMER, envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            return transportStore.consumeInTransaction(CONSUMER, envelope, now, null);
        }

        ParsedGitPayload parsed;
        try {
            parsed = parsePayload(envelope);
        } catch (IllegalArgumentException ex) {
            transportStore.quarantine(CONSUMER, envelope, ex.getMessage(), 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }

        // Filling a gap also applies the events that were parked behind it.
        var accepted = new ArrayList<BoardMutationMessage>();
        var outcome = automation.deliver(envelope, () -> transportStore.consumeInTransaction(CONSUMER, envelope, now,
                (conn, env) -> {
                    ParsedGitPayload p = parsePayload(env);
                    BoardMutationMessage hint = applyGitTransition(conn, env, p, now);
                    if (hint == null) return;
                    if (TransactionSynchronizationManager.isSynchronizationActive()) {
                        // Registered before the rules run, so the page hears about the move before their changes.
                        afterCommit(hint);
                    } else {
                        accepted.add(hint);
                    }
                    if (hint.type() == BoardMutationType.CARD_MOVED) automation.moved(hint);
                }));
        if (outcome == ConsumerDeliveryOutcome.COMMITTED_AND_ACKED) accepted.forEach(this::publish);
        return outcome;
    }

    private void afterCommit(BoardMutationMessage hint) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publish(hint);
            }
        });
    }

    /** The event is committed, so a failing hint must not make the broker deliver it again. */
    private void publish(BoardMutationMessage hint) {
        try {
            hints.accept(hint);
        } catch (RuntimeException failed) {
            log.warn("Board Git hint failed eventId={} exceptionType={}", hint.eventId(), failed.getClass().getSimpleName());
        }
    }

    /** Returns the hint to send after the commit, or null when nothing was accepted. */
    private BoardMutationMessage applyGitTransition(
            Connection conn, SplitEventEnvelope env, ParsedGitPayload payload, Instant now) throws SQLException {
        String targetCategory = switch (env.eventType()) {
            case "git.commit_linked" -> "IN_PROGRESS";
            case "git.pr_opened" -> "IN_REVIEW";
            case "git.pr_merged" -> "DONE";
            default -> throw new IllegalArgumentException("Unsupported git event: " + env.eventType());
        };
        int targetRank = statusRank(targetCategory);

        // Rules reorder other cards, so the board comes first, as in every REST write.
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id FROM boards WHERE id = (
                    SELECT c.board_id FROM tasks t JOIN columns c ON c.id = t.column_id WHERE t.id = ?) FOR UPDATE
                """)) {
            ps.setObject(1, payload.taskId());
            ps.executeQuery().close();
        }

        // Lock task row + read current column, board, archive state, and manual override timestamp
        UUID currentColumnId = null;
        String currentCategory = null;
        UUID boardId = null;
        boolean taskArchived = false;
        boolean boardArchived = false;
        Instant lastManualChangedAt = null;
        UUID keyWorkspaceId = null;
        int position = 0;

        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT t.column_id, c.status_category, c.board_id, t.is_archived, b.is_archived,
                       t.last_manual_status_changed_at, t.key_workspace_id, t."position"
                FROM tasks t
                JOIN columns c ON c.id = t.column_id
                JOIN boards b ON b.id = c.board_id
                WHERE t.id = ?
                FOR UPDATE OF t
                """)) {
            ps.setObject(1, payload.taskId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    currentColumnId = rs.getObject(1, UUID.class);
                    currentCategory = rs.getString(2);
                    boardId = rs.getObject(3, UUID.class);
                    taskArchived = rs.getBoolean(4);
                    boardArchived = rs.getBoolean(5);
                    Timestamp manualTs = rs.getTimestamp(6);
                    lastManualChangedAt = manualTs == null ? null : manualTs.toInstant();
                    keyWorkspaceId = rs.getObject(7, UUID.class);
                    position = rs.getInt(8);
                }
            }
        }

        // Cross-workspace or missing task -> NOOP (never mutate another tenant's task!)
        if (currentColumnId == null || !env.workspaceId().equals(keyWorkspaceId)) {
            return null;
        }

        String outcome;
        UUID destinationColumnId = null;

        if (taskArchived || boardArchived) {
            outcome = "ARCHIVED";
        } else if (lastManualChangedAt != null && !env.occurredAt().isAfter(lastManualChangedAt)) {
            // Manual status override guard: never regress a manually overridden status
            outcome = "STALE_MANUAL";
        } else if (statusRank(currentCategory) >= targetRank) {
            // Forward-only guard: e.g. already IN_PROGRESS on 2nd push, or DONE on stale git.pr_opened
            outcome = "NOOP";
        } else {
            // Locate unique target column on this board
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id FROM columns WHERE board_id = ? AND status_category = ? ORDER BY "position" ASC
                    """)) {
                ps.setObject(1, boardId);
                ps.setString(2, targetCategory);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        destinationColumnId = rs.getObject(1, UUID.class);
                        if (rs.next()) {
                            destinationColumnId = null;
                            outcome = "SKIPPED_TARGET_AMBIGUOUS";
                        } else {
                            outcome = "APPLIED";
                        }
                    } else {
                        outcome = "SKIPPED_TARGET_MISSING";
                    }
                }
            }
            if ("APPLIED".equals(outcome) && activeTasks(conn, destinationColumnId) >= maxTasksPerColumn) {
                // A later event of the task may still move it. Trying again now would only hold up its other events.
                outcome = "SKIPPED_TARGET_FULL";
                log.warn("Git move skipped, column is full columnId={} taskId={} eventId={}",
                        destinationColumnId, payload.taskId(), env.eventId());
            }
        }

        // Idempotent receipt in board_git_event_receipts
        int receiptInserted;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO board_git_event_receipts (
                    event_id, task_id, repository_id, workspace_id, event_type,
                    fingerprint, outcome, received_at, processed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """)) {
            ps.setObject(1, env.eventId());
            ps.setObject(2, payload.taskId());
            ps.setObject(3, payload.repositoryId());
            ps.setObject(4, env.workspaceId());
            ps.setString(5, env.eventType());
            ps.setString(6, sha256Hex(env.eventId() + ":" + env.eventType() + ":" + payload.taskId()));
            ps.setString(7, outcome);
            ps.setTimestamp(8, Timestamp.from(env.occurredAt()));
            ps.setTimestamp(9, Timestamp.from(now));
            receiptInserted = ps.executeUpdate();
        }
        if (receiptInserted == 0) {
            return null;
        }
        if (!"APPLIED".equals(outcome) || destinationColumnId == null) {
            // The card stays where it is, but its Git badge has changed.
            return hint(env, boardId, now, BoardMutationType.CARD_UPDATED, new BoardMutationData(
                    payload.taskId(), currentColumnId, null, null, null, null, List.of(currentColumnId),
                    List.of("gitActivity"), REFRESH));
        }

        // Apply task move + increment optimistic lock version. As in the monolith, the card goes to the end.
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE tasks
                SET column_id = ?, version = version + 1, updated_at = ?, "position" = (
                    SELECT COALESCE(MAX(d."position") + 1, 0) FROM tasks d WHERE d.column_id = ? AND NOT d.is_archived)
                WHERE id = ?
                """)) {
            ps.setObject(1, destinationColumnId);
            ps.setTimestamp(2, Timestamp.from(now));
            ps.setObject(3, destinationColumnId);
            ps.setObject(4, payload.taskId());
            ps.executeUpdate();
        }
        int newPosition = closeGaps(conn, currentColumnId, destinationColumnId, payload.taskId(), now);

        // Reports read cycle time, lead time, flow and burndown from this table only.
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO task_status_transitions (board_id, task_id, from_category, to_category, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            ps.setObject(1, boardId);
            ps.setObject(2, payload.taskId());
            ps.setString(3, currentCategory);
            ps.setString(4, targetCategory);
            ps.setTimestamp(5, Timestamp.from(now));
            ps.executeUpdate();
        }

        // Record GIT board_audit_events row
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO board_audit_events (
                    actor_id, action, resource_type, resource_id, workspace_id, correlation_id,
                    changed_fields, source_column_id, destination_column_id, cause, source_event_id,
                    created_at, updated_at
                ) VALUES (NULL, 'MOVE', 'TASK', ?, ?, ?, 'columnId', ?, ?, 'GIT', ?, ?, ?)
                """)) {
            ps.setObject(1, payload.taskId());
            ps.setObject(2, env.workspaceId());
            ps.setObject(3, env.correlationId());
            ps.setObject(4, currentColumnId);
            ps.setObject(5, destinationColumnId);
            ps.setObject(6, env.eventId());
            ps.setTimestamp(7, Timestamp.from(now));
            ps.setTimestamp(8, Timestamp.from(now));
            ps.executeUpdate();
        }

        // Atomically enqueue task.status_changed into Board's outbox (ai + notification)
        String statusPayload = "{\"taskId\":\"" + payload.taskId()
                + "\",\"boardId\":\"" + boardId
                + "\",\"sourceColumnId\":\"" + currentColumnId
                + "\",\"destinationColumnId\":\"" + destinationColumnId
                + "\",\"oldStatusCategory\":\"" + currentCategory
                + "\",\"newStatusCategory\":\"" + targetCategory
                + "\",\"cause\":\"GIT\"}";
        transportStore.enqueueInTransaction(
                conn, "board", "task.status_changed", env.workspaceId(), payload.taskId(),
                env.correlationId(), env.eventId(), statusPayload, now);

        var affected = new LinkedHashSet<>(List.of(currentColumnId, destinationColumnId));
        if ("DONE".equals(targetCategory)) {
            affected.addAll(activeDependentColumns(conn, payload.taskId()));
        }
        return hint(env, boardId, now, BoardMutationType.CARD_MOVED, new BoardMutationData(
                payload.taskId(), null, currentColumnId, destinationColumnId, position, newPosition,
                List.copyOf(affected), List.of("columnId", "position"), REFRESH));
    }

    /** Call it with the board locked: every other write that fills a column holds that lock too. */
    private static int activeTasks(Connection conn, UUID column) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT count(*) FROM tasks WHERE column_id = ? AND NOT is_archived")) {
            ps.setObject(1, column);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** Numbers the active cards of both columns from 0, under the board lock. Answers the place of the moved card. */
    private static int closeGaps(Connection conn, UUID source, UUID destination, UUID taskId, Instant now)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE tasks t SET "position" = o.place, updated_at = ?,
                    version = t.version + CASE WHEN t.id = ? THEN 0 ELSE 1 END
                FROM (SELECT id, ROW_NUMBER() OVER (PARTITION BY column_id ORDER BY "position", id) - 1 AS place
                      FROM tasks WHERE column_id IN (?, ?) AND NOT is_archived) o
                WHERE t.id = o.id AND t."position" <> o.place
                """)) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setObject(2, taskId); // its version has already gone up
            ps.setObject(3, source);
            ps.setObject(4, destination);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT \"position\" FROM tasks WHERE id = ?")) {
            ps.setObject(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static BoardMutationMessage hint(
            SplitEventEnvelope env, UUID boardId, Instant now, BoardMutationType type, BoardMutationData data) {
        return new BoardMutationMessage(BoardMutationMessage.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), type, boardId,
                now, env.correlationId(), null, data);
    }

    /** Cards that were blocked by this task change their badge when it is done. */
    private static List<UUID> activeDependentColumns(Connection conn, UUID taskId) throws SQLException {
        var columns = new ArrayList<UUID>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT DISTINCT t.column_id FROM task_links l JOIN tasks t ON t.id = l.blocked_task_id
                WHERE l.blocker_task_id = ? AND NOT t.is_archived
                """)) {
            ps.setObject(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getObject(1, UUID.class));
                }
            }
        }
        return columns;
    }

    private static int statusRank(String statusCategory) {
        if (statusCategory == null) {
            return 0;
        }
        return switch (statusCategory) {
            case "TODO" -> 1;
            case "IN_PROGRESS" -> 2;
            case "IN_REVIEW" -> 3;
            case "DONE" -> 4;
            default -> 0;
        };
    }

    private record ParsedGitPayload(UUID taskId, UUID repositoryId) {
    }

    private static ParsedGitPayload parsePayload(SplitEventEnvelope envelope) {
        JsonNode node;
        try {
            node = MAPPER.readTree(envelope.payloadJson());
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("MALFORMED_JSON_PAYLOAD");
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("INVALID_PAYLOAD_OBJECT");
        }
        UUID taskId = parseUuid(node.path("taskId").asText(null));
        UUID repoId = parseUuid(node.path("repositoryId").asText(null));
        if (taskId == null || !taskId.equals(envelope.aggregateId()) || repoId == null) {
            throw new IllegalArgumentException("INVALID_OR_MISMATCHED_GIT_PAYLOAD");
        }
        return new ParsedGitPayload(taskId, repoId);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
