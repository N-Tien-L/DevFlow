package io.devflow.board.internal;

import io.devflow.common.event.TaskReferencesRemovedEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Called while the Board deletion lock and transaction are held. */
@Component
class TaskReferenceLifecycle {
    private final JdbcTemplate jdbc;
    private final Sink sink;

    /** Takes one batch. {@code aggregateId} is the deleted task, or the board that is deleted with all its tasks. */
    interface Sink {
        void removed(UUID workspaceId, UUID aggregateId, TaskReferencesRemovedEvent event);
    }

    @Autowired
    TaskReferenceLifecycle(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this(jdbc, (workspace, aggregate, event) -> events.publishEvent(event));
    }

    TaskReferenceLifecycle(JdbcTemplate jdbc, Sink sink) {
        this.jdbc = jdbc;
        this.sink = sink;
    }

    void removeTask(UUID id, UUID workspaceId) {
        sink.removed(workspaceId, id, new TaskReferencesRemovedEvent(Set.of(id)));
    }

    void removeBoard(UUID id, UUID workspaceId) {
        // Keyset batches avoid loading an entire board's tasks into heap.
        UUID after = null;
        while (true) {
            var ids = after == null
                    ? jdbc.queryForList("SELECT t.id FROM tasks t JOIN columns c ON c.id=t.column_id "
                            + "WHERE c.board_id=? ORDER BY t.id LIMIT 100", UUID.class, id)
                    : jdbc.queryForList("SELECT t.id FROM tasks t JOIN columns c ON c.id=t.column_id "
                            + "WHERE c.board_id=? AND t.id>? ORDER BY t.id LIMIT 100", UUID.class, id, after);
            if (ids.isEmpty()) return;
            sink.removed(workspaceId, id, new TaskReferencesRemovedEvent(new HashSet<>(ids)));
            after = ids.get(ids.size() - 1);
        }
    }
}
