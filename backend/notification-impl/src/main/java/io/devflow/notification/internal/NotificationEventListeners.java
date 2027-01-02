package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationService.DeliveryRoute.CONFIGURED_CHANNELS;
import static io.devflow.notification.internal.NotificationService.DeliveryRoute.LEGACY_INBOX;
import static io.devflow.notification.internal.NotificationService.DeliveryRoute.LINKED_CI_SUMMARY;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.GitPrMergedEvent;
import io.devflow.common.event.GitPrOpenedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.TaskCommentedEvent;
import io.devflow.common.event.TaskCreatedEvent;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.common.event.TaskWatcherSubscribedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.internal.NotificationService.DeadlineRisk;
import io.devflow.notification.internal.NotificationService.DeliveryRoute;
import io.devflow.notification.internal.NotificationService.TaskAlert;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Delivers in-app and realtime alerts to assignees, mentioned members, and task watchers via BoardApi. */
@Component
public class NotificationEventListeners {
    private static final Logger log = LoggerFactory.getLogger(NotificationEventListeners.class);
    private final BoardApi board;
    private final AuthApi auth;
    private final NotificationService service;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;

    private final CiAlertPolicy ciAlerts;
    private final DeadlineAlertCollector deadlines;

    public NotificationEventListeners(BoardApi board, AuthApi auth, NotificationService service,
            ObjectMapper mapper, MeterRegistry metrics) {
        this(board, auth, service, mapper, metrics, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    NotificationEventListeners(BoardApi board, AuthApi auth, NotificationService service,
            ObjectMapper mapper, MeterRegistry metrics, CiAlertPolicy ciAlerts,
            DeadlineAlertCollector deadlines) {
        this.deadlines = deadlines;
        this.ciAlerts = ciAlerts;
        this.board = board;
        this.auth = auth;
        this.service = service;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    // fallbackExecution supports the Board publisher that already publishes AFTER_COMMIT,
    // and nontransactional system producers. Delivery always starts its own transaction.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskCreatedEvent event) {
        routeTask(event, event.taskId(), event.projectId(), event.eventId(), event.correlationId(),
                event.actorId() == null ? currentActor() : event.actorId(), null, List.of(), Category.ASSIGNMENT,
                "Task assigned", "A task has been assigned to you.", CONFIGURED_CHANNELS);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskAssignedEvent event) {
        routeTask(event, event.taskId(), event.workspaceId(), event.eventId(), event.correlationId(),
                event.actorId(), event.assigneeId(), List.of(), Category.ASSIGNMENT,
                "Task assigned", "A task has been assigned to you.", CONFIGURED_CHANNELS);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskStatusChangedEvent event) {
        consume(event, event.taskId(), event.eventId(), event.actorId(), "Task status changed",
                "The status of your task has changed.", true);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(GitPrOpenedEvent event) {
        consume(event, event.taskId(), null, event.actorId(), "Pull request opened",
                "A pull request linked to your task has been opened.", true);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(GitPrMergedEvent event) {
        consume(event, event.taskId(), null, event.actorId(), "Pull request merged",
                "A pull request linked to your task has been merged.", true);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(CiFailureSummarizedEvent event) {
        UUID id = linkedFailureId(event);
        // A held alert speaks for the linked failure: an item now would be early, and a later one a second one.
        if (id != null && ciAlerts != null && ciAlerts.holding()) {
            return;
        }
        routeTask(event, event.relatedTaskId(), null, id, null, id == null ? currentActor() : null,
                null, List.of(), Category.CI_FAILURE, "CI failure analyzed",
                "A CI failure linked to your task has been analyzed. Open the task to review it.",
                id == null ? LEGACY_INBOX : LINKED_CI_SUMMARY);
    }

    /** {@link CiAlertHold} listens to the event and calls this when the alert may go out. */
    public void on(CiTaskFailedEvent event) {
        send(event, null);
    }

    /** Returns {@code success}, {@code skipped} or {@code failure}. {@code words} may be null. */
    String send(CiTaskFailedEvent event, CiHeldAlertStore.Words words) {
        return routeTask(event, event.taskId(), event.workspaceId(), event.eventId(), event.correlationId(), null,
                null, List.of(), Category.CI_FAILURE, words == null ? "CI failure" : words.title(),
                words == null ? "A CI pipeline linked to your task failed." : words.content(), CONFIGURED_CHANNELS);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(RiskDeadlineFlaggedEvent event) {
        routeTask(event, event.taskId(), null, null, null, currentActor(), null, List.of(), Category.DEADLINE_RISK,
                "Deadline at risk", "Your task has a deadline risk. Open the task to review it.", CONFIGURED_CHANNELS,
                new DeadlineRisk(event.severity(), event.reasons(), deadlines));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskWatcherSubscribedEvent event) {
        String outcome = "skipped";
        try {
            if (event.watcherUserId().equals(event.actorId())) {
                return;
            }
            if (!auth.isWorkspaceMember(event.watcherUserId(), event.workspaceId())) {
                return;
            }
            service.deliver(
                    event.watcherUserId(),
                    event.eventId(),
                    event.workspaceId(),
                    event.taskId(),
                    event.eventType(),
                    "Added as task watcher",
                    "You were added as a watcher on a task. You will receive updates when it changes.");
            outcome = "success";
        } catch (RuntimeException exception) {
            outcome = "failure";
            log.error("Notification event consumer failed type={} exceptionType={}",
                    event.eventType(), exception.getClass().getSimpleName());
        } finally {
            recordConsumeMetric(event, outcome);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskCommentedEvent event) {
        routeTask(event, event.taskId(), event.workspaceId(), event.eventId(), null, event.actorId(),
                null, event.mentionedUserIds(), Category.COMMENT, "New task comment",
                "A new comment was added to " + event.taskKey() + ": " + event.excerpt(), CONFIGURED_CHANNELS);
    }

    private String routeTask(DevFlowEvent event, UUID task, UUID workspace, UUID eventId, UUID correlation,
            UUID actor, UUID expectedAssignee, List<UUID> mentions, Category category,
            String title, String content, DeliveryRoute route) {
        return routeTask(event, task, workspace, eventId, correlation, actor, expectedAssignee, mentions, category,
                title, content, route, null);
    }

    private String routeTask(DevFlowEvent event, UUID task, UUID workspace, UUID eventId, UUID correlation,
            UUID actor, UUID expectedAssignee, List<UUID> mentions, Category category,
            String title, String content, DeliveryRoute route, DeadlineRisk risk) {
        String outcome = "skipped";
        try {
            if (task == null) {
                return outcome;
            }
            TaskContext context = board.findTaskContext(task).orElse(null);
            if (context == null || !context.active() || context.boardId() == null
                    || workspace != null && !workspace.equals(context.workspaceId())
                    || expectedAssignee != null && !context.assigneeIds().contains(expectedAssignee)) {
                return outcome;
            }
            Map<UUID, Category> recipients = new LinkedHashMap<>();
            mentions.forEach(mentioned -> recipients.put(mentioned, Category.MENTION));
            if (expectedAssignee != null) {
                recipients.putIfAbsent(expectedAssignee, category);
            } else {
                for (UUID assigneeId : context.assigneeIds()) {
                    if (assigneeId != null) {
                        recipients.putIfAbsent(assigneeId, category);
                    }
                }
            }
            boolean failed = false;
            if (category != Category.ASSIGNMENT) {
                try {
                    board.findTaskWatcherIds(task).forEach(watcher -> recipients.putIfAbsent(watcher, category));
                } catch (RuntimeException exception) {
                    failed = true;
                    log.warn("Notification watcher lookup failed type={}", event.eventType());
                }
            }
            recipients.remove(null);
            recipients.remove(actor);
            UUID stableId = eventId == null ? legacyEventId(event) : eventId;
            for (var recipient : recipients.entrySet()) {
                try {
                    if (!auth.isWorkspaceMember(recipient.getKey(), context.workspaceId())) {
                        continue;
                    }
                    boolean mention = recipient.getValue() == Category.MENTION;
                    service.deliver(new TaskAlert(recipient.getKey(), stableId, context.workspaceId(), task,
                            recipient.getValue(), correlation, event.occurredAt(),
                            mention ? "task.comment_mentioned" : event.eventType(),
                            mention ? "Comment mention" : title,
                            mention && event instanceof TaskCommentedEvent comment
                                    ? "You were mentioned in a comment on " + comment.taskKey() + ": " + comment.excerpt()
                                    : content, risk), route);
                    outcome = "success";
                } catch (RuntimeException exception) {
                    failed = true;
                    log.warn("Notification task delivery failed type={}", event.eventType());
                }
            }
            if (failed) {
                outcome = "failure";
            }
        } catch (RuntimeException exception) {
            outcome = "failure";
            log.warn("Notification task routing failed type={}", event.eventType());
        } finally {
            recordConsumeMetric(event, outcome);
        }
        return outcome;
    }

    private static UUID linkedFailureId(CiFailureSummarizedEvent event) {
        if (event.relatedTaskId() == null || event.pipelineId() == null) {
            return null;
        }
        try {
            UUID pipeline = UUID.fromString(event.pipelineId());
            if (!pipeline.toString().equalsIgnoreCase(event.pipelineId())) {
                return null;
            }
            return CiTaskFailedEvent.idFor(pipeline, event.relatedTaskId());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private void recordConsumeMetric(DevFlowEvent event, String outcome) {
        try {
            metrics.counter("devflow.task.events.consume", "eventType", event.eventType(),
                    "consumer", "notification", "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Notification consumer metric unavailable type={}", event.eventType());
        }
    }

    private void consume(DevFlowEvent event, UUID taskId, UUID eventId, UUID actorId, String title, String content,
            boolean includeWatchers) {
        String outcome = "skipped";
        try {
            if (taskId == null) { return; }
            var task = board.findTask(taskId);
            if (task.isEmpty()) { return; }
            var summary = task.get();
            // Webhooks/background Git events must use their producer-supplied identity,
            // never whichever request principal happens to publish them.
            boolean gitEvent = event instanceof GitPrOpenedEvent || event instanceof GitPrMergedEvent
                    || event instanceof TaskStatusChangedEvent status
                            && status.cause() == TaskStatusChangedEvent.StatusChangeCause.GIT;
            UUID actor = actorId == null && !gitEvent ? currentActor() : actorId;

            Set<UUID> recipients = new LinkedHashSet<>();
            for (UUID assigneeId : summary.assigneeIds()) {
                if (assigneeId != null) {
                    recipients.add(assigneeId);
                }
            }
            boolean failed = false;
            if (includeWatchers) {
                try {
                    for (UUID watcherId : Objects.requireNonNullElse(board.findTaskWatcherIds(taskId), List.<UUID>of())) {
                        if (watcherId != null) {
                            recipients.add(watcherId);
                        }
                    }
                } catch (RuntimeException exception) {
                    failed = true;
                    log.error("Notification watcher lookup failed type={} exceptionType={}",
                            event.eventType(), exception.getClass().getSimpleName());
                }
            }

            UUID stableId = eventId == null ? legacyEventId(event) : eventId;
            boolean deliveredAny = false;
            for (UUID recipient : recipients) {
                if (recipient.equals(actor)) {
                    continue;
                }
                try {
                    if (!auth.isWorkspaceMember(recipient, summary.projectId())) {
                        continue;
                    }
                    service.deliver(recipient, stableId, summary.projectId(), taskId,
                            event.eventType(), title, content);
                    deliveredAny = true;
                } catch (RuntimeException exception) {
                    failed = true;
                    // Never log event payloads, content, exception messages, or user identities.
                    log.error("Notification event consumer failed type={} exceptionType={}",
                            event.eventType(), exception.getClass().getSimpleName());
                }
            }
            outcome = failed ? "failure" : (deliveredAny ? "success" : "skipped");
        } catch (RuntimeException exception) {
            outcome = "failure";
            // Never log event payloads, content, exception messages, or user identities.
            log.error("Notification event consumer failed type={} exceptionType={}",
                    event.eventType(), exception.getClass().getSimpleName());
        } finally {
            recordConsumeMetric(event, outcome);
        }
    }

    private UUID legacyEventId(DevFlowEvent event) {
        try {
            // Includes event class/type and occurredAt; identical replays yield the same id.
            byte[] payload;
            if (event instanceof GitPrOpenedEvent || event instanceof GitPrMergedEvent) {
                var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.valueToTree(event);
                // Preserve already persisted fallback IDs from before actorId was added.
                tree.remove("actorId");
                payload = mapper.writeValueAsBytes(tree);
            } else {
                payload = mapper.writeValueAsBytes(event);
            }
            byte[] prefix = event.eventType().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] key = new byte[prefix.length + 1 + payload.length];
            System.arraycopy(prefix, 0, key, 0, prefix.length);
            System.arraycopy(payload, 0, key, prefix.length + 1, payload.length);
            return UUID.nameUUIDFromBytes(key);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot identify legacy notification event");
        }
    }

    private static UUID currentActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedActor actor ? actor.userId() : null;
    }
}
