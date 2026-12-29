package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code task.watcher_subscribed} — published by Board after a watcher subscription commits and consumed by
 * Notification (ARCHITECTURE.md Section 4). Carries only IDs and correlation metadata, never user PII.
 *
 * @param eventId       stable event id for deduplication
 * @param taskId        watched task id
 * @param boardId       owning board id
 * @param workspaceId   workspace id for recipient membership checks
 * @param watcherUserId subscribed watcher user id
 * @param actorId       authenticated actor who added the watcher (self-subscribes skip self-notification)
 * @param correlationId originating request correlation id
 * @param occurredAt    publication time
 */
public record TaskWatcherSubscribedEvent(
        UUID eventId,
        UUID taskId,
        UUID boardId,
        UUID workspaceId,
        UUID watcherUserId,
        UUID actorId,
        UUID correlationId,
        Instant occurredAt)
        implements DevFlowEvent {

    public TaskWatcherSubscribedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(watcherUserId, "watcherUserId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public String eventType() {
        return EventTypes.TASK_WATCHER_SUBSCRIBED;
    }
}
