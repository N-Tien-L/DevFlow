package io.devflow.board.internal;

import io.devflow.common.event.TaskCommentedEvent;
import io.devflow.common.event.TaskCreatedEvent;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.common.event.TaskWatcherSubscribedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Publishes immutable task event snapshots after commit, or appends them to the split outbox before commit. */
@Component
public class TaskEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TaskEventPublisher.class);

    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final Consumer<DevFlowEvent> outbox;

    @Autowired
    public TaskEventPublisher(
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(eventPublisher, meterRegistryProvider, null);
    }

    TaskEventPublisher(ApplicationEventPublisher eventPublisher,
            ObjectProvider<MeterRegistry> meterRegistryProvider, Consumer<DevFlowEvent> outbox) {
        this.eventPublisher = eventPublisher;
        this.meterRegistryProvider = meterRegistryProvider;
        this.outbox = outbox;
    }

    public void publishAssigned(UUID taskId, UUID boardId, UUID workspaceId, UUID assigneeId, UUID actorId) {
        if (assigneeId == null || assigneeId.equals(actorId)) return;
        requireTransactionSynchronization();
        publish(new TaskAssignedEvent(UUID.randomUUID(), workspaceId, boardId, taskId,
                assigneeId, actorId, BoardRequestContext.correlationId(), java.time.Instant.now()));
    }

    /** The split transport has a separate initial assignment event per assignee. */
    void publishInitialAssignments(UUID taskId, UUID boardId, UUID workspaceId, List<UUID> assignees, UUID actorId) {
        if (outbox == null || assignees.isEmpty()) return;
        requireTransactionSynchronization();
        UUID correlationId = BoardRequestContext.correlationId();
        var occurredAt = java.time.Instant.now();
        for (UUID assigneeId : assignees) {
            if (assigneeId.equals(actorId)) continue;
            publish(new TaskAssignedEvent(UUID.randomUUID(), workspaceId, boardId, taskId,
                    assigneeId, actorId, correlationId, occurredAt));
        }
    }

    /**
     * A rule assigned somebody. The monolith tells them through the change that started the rule. The split alerts
     * a new assignee by this event only.
     */
    void publishAutomatedAssignment(UUID taskId, UUID boardId, UUID workspaceId, UUID assigneeId, UUID actorId) {
        if (outbox != null) publishAssigned(taskId, boardId, workspaceId, assigneeId, actorId);
    }

    public void publishCreated(
            UUID taskId,
            UUID boardId,
            UUID workspaceId,
            UUID columnId,
            String description,
            UUID actorId) {
        requireTransactionSynchronization();
        TaskCreatedEvent event = new TaskCreatedEvent(
                taskId,
                workspaceId,
                description,
                boardId,
                columnId,
                UUID.randomUUID(),
                BoardRequestContext.correlationId(),
                actorId,
                java.time.Instant.now());
        publish(event);
    }

    public void publishStatusChanged(
            UUID taskId,
            UUID boardId,
            UUID workspaceId,
            UUID sourceColumnId,
            UUID destinationColumnId,
            String oldStatus,
            String newStatus,
            String oldStatusCategory,
            String newStatusCategory,
            TaskStatusChangedEvent.StatusChangeCause cause,
            UUID actorId) {
        requireTransactionSynchronization();
        TaskStatusChangedEvent event = new TaskStatusChangedEvent(
                taskId,
                oldStatus,
                newStatus,
                cause,
                boardId,
                workspaceId,
                sourceColumnId,
                destinationColumnId,
                oldStatusCategory,
                newStatusCategory,
                UUID.randomUUID(),
                BoardRequestContext.correlationId(),
                actorId,
                java.time.Instant.now());
        publish(event);
    }

    public void publishCommented(
            UUID taskId,
            UUID boardId,
            UUID workspaceId,
            String taskKey,
            UUID commentId,
            UUID actorId,
            UUID assigneeId,
            java.util.List<UUID> mentionedUserIds,
            String excerpt) {
        requireTransactionSynchronization();
        TaskCommentedEvent event = new TaskCommentedEvent(
                taskId,
                boardId,
                workspaceId,
                taskKey,
                commentId,
                commentId,
                actorId,
                assigneeId,
                mentionedUserIds,
                excerpt,
                java.time.Instant.now());
        publish(event);
    }

    public void publishWatcherSubscribed(
            UUID taskId,
            UUID boardId,
            UUID workspaceId,
            UUID watcherUserId,
            UUID actorId) {
        requireTransactionSynchronization();
        TaskWatcherSubscribedEvent event = new TaskWatcherSubscribedEvent(
                UUID.randomUUID(),
                taskId,
                boardId,
                workspaceId,
                watcherUserId,
                actorId,
                BoardRequestContext.correlationId(),
                java.time.Instant.now());
        publish(event);
    }

    private static void requireTransactionSynchronization() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Task events must be registered inside an active transaction");
        }
    }

    private void publish(DevFlowEvent event) {
        if (outbox != null) {
            if (!(event instanceof TaskAssignedEvent assigned) || AssignedOnce.first(assigned)) outbox.accept(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                dispatch(event);
            }
        });
    }

    /** A rule and the write that started it can both report one assignment. The transaction sends it once. */
    private static final class AssignedOnce implements TransactionSynchronization {
        private final Set<List<UUID>> sent = new HashSet<>();

        static boolean first(TaskAssignedEvent event) {
            AssignedOnce current = TransactionSynchronizationManager.getSynchronizations().stream()
                    .filter(AssignedOnce.class::isInstance).map(AssignedOnce.class::cast).findFirst().orElse(null);
            if (current == null) {
                current = new AssignedOnce();
                TransactionSynchronizationManager.registerSynchronization(current);
            }
            return current.sent.add(List.of(event.taskId(), event.assigneeId()));
        }
    }

    private void dispatch(DevFlowEvent event) {
        String eventType = event.eventType();
        long startedAt = System.nanoTime();
        String outcome = "success";
        try {
            eventPublisher.publishEvent(event);
            if (event instanceof TaskCreatedEvent created) {
                log.info("Dispatched task event type={} eventId={} taskId={} boardId={} workspaceId={} "
                                + "columnId={} correlationId={} actorId={}",
                        eventType, created.eventId(), created.taskId(), created.boardId(), created.projectId(),
                        created.columnId(), created.correlationId(), created.actorId());
            } else if (event instanceof TaskAssignedEvent assigned) {
                log.info("Dispatched task event type={} eventId={} taskId={} boardId={} workspaceId={}",
                        eventType, assigned.eventId(), assigned.taskId(), assigned.boardId(), assigned.workspaceId());
            } else if (event instanceof TaskStatusChangedEvent changed) {
                log.info("Dispatched task event type={} eventId={} taskId={} boardId={} workspaceId={} "
                                + "sourceColumnId={} destinationColumnId={} cause={} correlationId={} actorId={}",
                        eventType, changed.eventId(), changed.taskId(), changed.boardId(), changed.workspaceId(),
                        changed.sourceColumnId(), changed.destinationColumnId(), changed.cause(),
                        changed.correlationId(), changed.actorId());
            } else if (event instanceof TaskCommentedEvent commented) {
                log.info("Dispatched task event type={} eventId={} taskId={} boardId={} workspaceId={} "
                                + "commentId={} actorId={} assigneeId={} mentionCount={}",
                        eventType, commented.eventId(), commented.taskId(), commented.boardId(),
                        commented.workspaceId(), commented.commentId(), commented.actorId(),
                        commented.assigneeId(), commented.mentionedUserIds().size());
            } else if (event instanceof TaskWatcherSubscribedEvent subscribed) {
                log.info("Dispatched task event type={} eventId={} taskId={} boardId={} workspaceId={} "
                                + "watcherUserId={} actorId={} correlationId={}",
                        eventType, subscribed.eventId(), subscribed.taskId(), subscribed.boardId(),
                        subscribed.workspaceId(), subscribed.watcherUserId(), subscribed.actorId(),
                        subscribed.correlationId());
            }
        } catch (RuntimeException exception) {
            outcome = "failure";
            UUID eventId;
            UUID taskId;
            if (event instanceof TaskCreatedEvent created) {
                eventId = created.eventId();
                taskId = created.taskId();
            } else if (event instanceof TaskStatusChangedEvent changed) {
                eventId = changed.eventId();
                taskId = changed.taskId();
            } else if (event instanceof TaskCommentedEvent commented) {
                eventId = commented.eventId();
                taskId = commented.taskId();
            } else if (event instanceof TaskWatcherSubscribedEvent subscribed) {
                eventId = subscribed.eventId();
                taskId = subscribed.taskId();
            } else {
                eventId = event instanceof TaskAssignedEvent assigned ? assigned.eventId() : null;
                taskId = event instanceof TaskAssignedEvent assigned ? assigned.taskId() : null;
            }
            log.error("Task event dispatch failed type={} eventId={} taskId={} exceptionType={}",
                    eventType, eventId, taskId, exception.getClass().getSimpleName());
        } finally {
            recordDispatchMetrics(eventType, outcome, System.nanoTime() - startedAt);
        }
    }

    private void recordDispatchMetrics(String eventType, String outcome, long elapsedNanos) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry == null) {
                return;
            }
            registry.counter("devflow.task.events.dispatch", "eventType", eventType, "outcome", outcome)
                    .increment();
            Timer.builder("devflow.task.events.dispatch.duration")
                    .tag("eventType", eventType)
                    .tag("outcome", outcome)
                    .register(registry)
                    .record(elapsedNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException exception) {
            log.warn("Task event dispatch metric failed type={} exceptionType={}",
                    eventType, exception.getClass().getSimpleName());
        }
    }
}
