package io.devflow.notification.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.GitPrMergedEvent;
import io.devflow.common.event.GitPrOpenedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Target;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Enqueues chat webhook deliveries for the four subscribed event families (T-063 Task 3.3, design D9).
 *
 * <p>Runs after the producing transaction commits (with {@code fallbackExecution} for producers that
 * publish outside one), exactly like {@code NotificationEventListeners.java:83-112}. The payload is
 * rendered at enqueue time inside a short local transaction — no outbound HTTP ever runs here — so a
 * retry is byte-identical and the worker needs no cross-module call.
 *
 * <p>Trap C5: {@link RiskDeadlineFlaggedEvent} carries neither a workspace nor an event id. A
 * sprint-only flag ({@code taskId == null}) is skipped, the workspace is resolved through
 * {@link BoardApi#findTaskContext}, and the event id is derived with {@code legacyEventId}-equivalent
 * canonicalisation so {@code UNIQUE (destination_id, event_id)} keeps deduplicating replays. A task
 * that no longer resolves — or moved to another workspace — is counted as {@code skipped}, never as a
 * provider failure.
 *
 * <p>Delivery is deliberately independent of user preferences, mutes and email settings: this class
 * has no such collaborator (design D9, spec "Member mutes or opts out").
 */
@Component
class ChatWebhookEventListeners {
    private static final Logger log = LoggerFactory.getLogger(ChatWebhookEventListeners.class);

    private final BoardApi board;
    private final ChatWebhookDeliveryStore store;
    private final ChatWebhookRenderer renderer;
    private final ChatWebhookMetrics metrics;
    private final TransactionOperations transactions;
    /** The application mapper (Java time registered): fallback ids must match the email listener's. */
    private final ObjectMapper canonical;
    private final NotificationWorkspaceWriteFence writeFence;

    ChatWebhookEventListeners(BoardApi board, ChatWebhookDeliveryStore store, ChatWebhookRenderer renderer,
            ChatWebhookMetrics metrics, TransactionOperations transactions, ObjectMapper canonical) {
        this(board, store, renderer, metrics, transactions, canonical,
                NotificationWorkspaceWriteFence.legacyBackwardCompatible());
    }

    @org.springframework.beans.factory.annotation.Autowired
    ChatWebhookEventListeners(BoardApi board, ChatWebhookDeliveryStore store, ChatWebhookRenderer renderer,
            ChatWebhookMetrics metrics, TransactionOperations transactions, ObjectMapper canonical,
            NotificationWorkspaceWriteFence writeFence) {
        this.board = board;
        this.store = store;
        this.renderer = renderer;
        this.metrics = metrics;
        this.transactions = transactions;
        this.canonical = canonical;
        this.writeFence = writeFence;
    }

    /** {@link CiAlertHold} listens to the event and calls this when the alert may go out. */
    public void on(CiTaskFailedEvent event) {
        send(event);
    }

    /** False when a message could not be queued and the caller should try again. */
    boolean send(CiTaskFailedEvent event) {
        return enqueue(event, event.taskId(), event.workspaceId(), event.eventId(), event.correlationId(),
                ChatWebhookEventFamily.CI_FAILURE, null, null, null);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(GitPrOpenedEvent event) {
        enqueue(event, event.taskId(), event.workspaceId(), event.eventId(), null, ChatWebhookEventFamily.PR_OPENED,
                event.repo(), event.prUrl(), "Pull request opened");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(GitPrMergedEvent event) {
        enqueue(event, event.taskId(), event.workspaceId(), event.eventId(), null, ChatWebhookEventFamily.PR_MERGED,
                event.repo(), event.prUrl(), "Pull request merged");
    }

    /**
     * Trap C5: no workspace and no event id on the event. A sprint-only flag is skipped; otherwise the
     * workspace comes from the task context and the event id is derived deterministically.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(RiskDeadlineFlaggedEvent event) {
        if (event.taskId() == null) {
            // The destination model is task-scoped: a sprint-wide flag has nothing to link or deduplicate on.
            recordEnqueue(ChatWebhookMetrics.NO_PLATFORM, event.eventType(), "skipped");
            return;
        }
        enqueue(event, event.taskId(), null, null, null, ChatWebhookEventFamily.DEADLINE_RISK, null, null,
                event.reason());
    }

    /**
     * One enqueue decision for one event. {@code workspaceId} and {@code eventId} may be null: both are
     * resolved here, and either failure is a {@code skipped} outcome, not a provider failure.
     */
    private boolean enqueue(DevFlowEvent event, UUID taskId, UUID workspaceId, UUID eventId, UUID correlationId,
            ChatWebhookEventFamily family, String repository, String repositoryLink, String summary) {
        try {
            if (taskId == null) {
                recordEnqueue(ChatWebhookMetrics.NO_PLATFORM, event.eventType(), "skipped");
                return true;
            }
            TaskContext context = board.findTaskContext(taskId).orElse(null);
            if (context == null || !context.active() || context.boardId() == null
                    || workspaceId != null && !workspaceId.equals(context.workspaceId())) {
                recordEnqueue(ChatWebhookMetrics.NO_PLATFORM, event.eventType(), "skipped");
                return true;
            }
            UUID workspace = context.workspaceId();
            UUID stableId = eventId == null ? legacyEventId(event) : eventId;
            UUID correlation = correlationId == null ? stableId : correlationId;
            TaskSummary task = lookupTask(taskId);
            List<Target> targets = store.targets(workspace, family);
            if (targets.isEmpty()) {
                recordEnqueue(ChatWebhookMetrics.NO_PLATFORM, event.eventType(), "skipped");
                return true;
            }
            String title = task == null ? null : task.title();
            for (Target target : targets) {
                ChatWebhookMessage message = new ChatWebhookMessage(family, null, context.boardId(), taskId, title,
                        repository, repositoryLink, summary);
                String payload = renderer.render(target.platform(), message);
                // A duplicate replay is a normal outcome: the unique index keeps exactly one row, and the
                // delivery counter is not incremented here because nothing has been delivered yet.
                Boolean.TRUE.equals(transactions.execute(status -> {
                    writeFence.require(workspace);
                    return store.enqueue(target.id(), workspace, stableId, event.eventType(), taskId, correlation,
                            payload, event.occurredAt());
                }));
            }
        } catch (RuntimeException exception) {
            // Never log the payload, the task title or an exception message; only the event type.
            log.warn("Chat webhook enqueue failed eventType={} exceptionType={}", event.eventType(),
                    exception.getClass().getSimpleName());
            recordEnqueue(ChatWebhookMetrics.NO_PLATFORM, event.eventType(), "failed");
            return false;
        }
        return true;
    }

    private TaskSummary lookupTask(UUID taskId) {
        try {
            return board.findTask(taskId).orElse(null);
        } catch (RuntimeException exception) {
            // The title is cosmetic; a failed lookup must not stop the delivery.
            return null;
        }
    }

    /**
     * Deterministic identity for events without an {@code eventId} (matching
     * {@code NotificationEventListeners.legacyEventId}): the event type plus a canonical JSON form, with
     * {@code actorId} removed for PR events so the fallback ids stay stable across producers.
     */
    private UUID legacyEventId(DevFlowEvent event) {
        try {
            byte[] payload;
            if (event instanceof GitPrOpenedEvent || event instanceof GitPrMergedEvent) {
                var tree = (com.fasterxml.jackson.databind.node.ObjectNode) canonical.valueToTree(event);
                tree.remove("actorId");
                payload = canonical.writeValueAsBytes(tree);
            } else {
                payload = canonical.writeValueAsBytes(event);
            }
            byte[] prefix = event.eventType().getBytes(StandardCharsets.UTF_8);
            byte[] key = new byte[prefix.length + 1 + payload.length];
            System.arraycopy(prefix, 0, key, 0, prefix.length);
            System.arraycopy(payload, 0, key, prefix.length + 1, payload.length);
            return UUID.nameUUIDFromBytes(key);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot identify legacy webhook event");
        }
    }

    private void recordEnqueue(String platform, String eventType, String outcome) {
        metrics.delivery(platform, eventType, outcome);
    }
}
