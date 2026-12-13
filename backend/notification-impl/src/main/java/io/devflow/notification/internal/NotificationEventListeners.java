package io.devflow.notification.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.GitPrMergedEvent;
import io.devflow.common.event.GitPrOpenedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.TaskCommentedEvent;
import io.devflow.common.event.TaskCreatedEvent;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.devflow.common.event.TaskWatcherSubscribedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashSet;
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

    public NotificationEventListeners(BoardApi board, AuthApi auth, NotificationService service,
            ObjectMapper mapper, MeterRegistry metrics) {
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
        consume(event, event.taskId(), event.eventId(), event.actorId(), "Task assigned",
                "A task has been assigned to you.", false);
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
        consume(event, event.relatedTaskId(), null, null, "CI failure analyzed",
                "A CI failure linked to your task has been analyzed. Open the task to review it.", true);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(RiskDeadlineFlaggedEvent event) {
        consume(event, event.taskId(), null, null, "Deadline at risk",
                "Your task has a deadline risk. Open the task to review it.", true);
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
        boolean failed = false;
        Set<UUID> seen = new HashSet<>();
        for (UUID mentionedId : event.mentionedUserIds()) {
            if (mentionedId == null || mentionedId.equals(event.actorId()) || !seen.add(mentionedId)) {
                continue;
            }
            try {
                deliverIfMember(event, mentionedId, "task.comment_mentioned", "Comment mention",
                        "You were mentioned in a comment on " + event.taskKey() + ": " + event.excerpt());
            } catch (RuntimeException exception) {
                failed = true;
            }
        }
        UUID assigneeId = event.assigneeId();
        if (assigneeId != null && !assigneeId.equals(event.actorId()) && seen.add(assigneeId)) {
            try {
                deliverIfMember(event, assigneeId, "task.commented", "New task comment",
                        "A new comment was added to " + event.taskKey() + ": " + event.excerpt());
            } catch (RuntimeException exception) {
                failed = true;
            }
        }
        List<UUID> watcherIds = List.of();
        try {
            watcherIds = Objects.requireNonNullElse(board.findTaskWatcherIds(event.taskId()), List.<UUID>of());
        } catch (RuntimeException exception) {
            failed = true;
            log.error("Notification watcher lookup failed type={} exceptionType={}",
                    event.eventType(), exception.getClass().getSimpleName());
        }
        for (UUID watcherId : watcherIds) {
            if (watcherId == null || watcherId.equals(event.actorId()) || !seen.add(watcherId)) {
                continue;
            }
            try {
                deliverIfMember(event, watcherId, "task.commented", "New task comment",
                        "A new comment was added to " + event.taskKey() + ": " + event.excerpt());
            } catch (RuntimeException exception) {
                failed = true;
            }
        }
        recordConsumeMetric(event, failed ? "failure" : "success");
    }

    /**
     * Delivers one comment alert after rechecking current membership. A failure for one recipient never blocks the
     * others; the caller records the failure outcome for the event.
     */
    private boolean deliverIfMember(TaskCommentedEvent event, UUID recipientId, String type, String title,
            String content) {
        try {
            if (!auth.isWorkspaceMember(recipientId, event.workspaceId())) {
                return false;
            }
            service.deliver(recipientId, event.eventId(), event.workspaceId(), event.taskId(), type, title, content);
            return true;
        } catch (RuntimeException exception) {
            log.error("Comment notification delivery failed type={} exceptionType={}",
                    type, exception.getClass().getSimpleName());
            throw exception;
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
            if (summary.assigneeId() != null) {
                recipients.add(summary.assigneeId());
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
