package io.devflow.split;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.devflow.board.internal.BoardRestConfiguration;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.TaskCreatedEvent;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Appends Board domain events on the same JDBC connection as the JPA mutation and audit. */
final class BoardTaskOutbox implements BoardRestConfiguration.TaskOutbox {
    private final JdbcTemplate jdbc;
    private final JdbcSplitTransportStore transport;

    BoardTaskOutbox(DataSource dataSource, JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.transport = new JdbcSplitTransportStore(dataSource, null);
    }

    @Override
    public void accept(DevFlowEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Board outbox must use the business transaction");
        }
        var payload = JsonNodeFactory.instance.objectNode();
        switch (event) {
            case TaskCreatedEvent created -> {
                payload.put("taskId", created.taskId().toString());
                payload.put("boardId", created.boardId().toString());
                payload.put("columnId", created.columnId().toString());
                enqueue(created, created.projectId(), created.taskId(), created.correlationId(), payload.toString());
            }
            case TaskAssignedEvent assigned -> {
                payload.put("taskId", assigned.taskId().toString());
                payload.put("assigneeId", assigned.assigneeId().toString());
                enqueue(assigned, assigned.workspaceId(), assigned.taskId(), assigned.correlationId(), payload.toString());
            }
            case TaskStatusChangedEvent changed -> {
                payload.put("taskId", changed.taskId().toString());
                payload.put("boardId", changed.boardId().toString());
                payload.put("targetColumnId", changed.destinationColumnId().toString());
                payload.put("version", jdbc.queryForObject(
                        "SELECT version FROM tasks WHERE id=?", Long.class, changed.taskId()));
                enqueue(changed, changed.workspaceId(), changed.taskId(), changed.correlationId(), payload.toString());
            }
            default -> throw new IllegalArgumentException("Unsupported Board REST outbox event");
        }
    }

    private void enqueue(DevFlowEvent event, UUID workspace, UUID task, UUID correlation, String payload) {
        Instant occurredAt = event.occurredAt();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            transport.enqueueInTransaction(connection, "board", event.eventType(), workspace, task, correlation,
                    correlation, payload, occurredAt);
            return null;
        });
    }
}
