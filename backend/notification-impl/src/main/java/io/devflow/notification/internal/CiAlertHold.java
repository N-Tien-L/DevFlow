package io.devflow.notification.internal;

import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.internal.CiHeldAlertStore.Alert;
import io.devflow.notification.internal.CiHeldAlertStore.Result;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Holds the alert of a failed run until the analysis has finished or its time is up (ci-ai-flow-redesign D7), then
 * sends it through the same path as before: inbox, email, push, realtime and chat webhooks.
 *
 * <p>No transaction is open while an alert is sent: the send takes the workspace lock on its own connection. A claim
 * is a lease, and receipts and the unique keys of the queues keep a second try from sending twice.
 */
@Component
class CiAlertHold {
    private static final Logger log = LoggerFactory.getLogger(CiAlertHold.class);

    private final CiAlertPolicy policy;
    private final CiHeldAlertStore store;
    private final NotificationEventListeners alerts;
    private final ChatWebhookEventListeners chat;
    private final NotificationWorkspaceWriteFence writeFence;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final MeterRegistry metrics;

    CiAlertHold(CiAlertPolicy policy, JdbcTemplate jdbc, NotificationEventListeners alerts,
            ChatWebhookEventListeners chat, NotificationWorkspaceWriteFence writeFence,
            PlatformTransactionManager transactionManager, Clock clock, MeterRegistry metrics) {
        this.policy = policy;
        this.store = new CiHeldAlertStore(jdbc);
        this.alerts = alerts;
        this.chat = chat;
        this.writeFence = writeFence;
        this.clock = clock;
        this.metrics = metrics;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(CiTaskFailedEvent event) {
        if (!policy.holding()) {
            sendNow(event);
            return;
        }
        boolean finished;
        try {
            finished = Boolean.TRUE.equals(transaction.execute(status -> hold(event)));
        } catch (NotificationWorkspaceWriteDeniedException erased) {
            count("dropped", 1);
            return;
        } catch (RuntimeException failure) {
            // The event does not come again: an early alert is better than none.
            log.warn("CI alert hold failed eventId={} exceptionType={}", event.eventId(),
                    failure.getClass().getSimpleName());
            count("error", 1);
            sendNow(event);
            return;
        }
        if (finished) {
            transaction.execute(status -> store.claim(event.eventId(), clock.instant())).ifPresent(this::send);
        }
    }

    /** Returns true when the result was there first, so the alert is due now. */
    private boolean hold(CiTaskFailedEvent event) {
        writeFence.require(event.workspaceId());
        store.lockPipeline(event.workspaceId(), event.pipelineId());
        var result = store.result(event.workspaceId(), event.pipelineId());
        if (result.map(Result::repeated).orElse(false)) {
            count("repeated", 1);
            return false;
        }
        Instant now = clock.instant();
        store.hold(new Alert(event.eventId(), event.workspaceId(), event.repositoryId(), event.pipelineId(),
                event.taskId(), event.correlationId(), event.occurredAt(), 0),
                result.isPresent() ? now : now.plus(policy.delay()), now);
        return result.isPresent();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(CiAnalysisFinishedEvent event) {
        if (!policy.holding()) {
            return;
        }
        try {
            transaction.executeWithoutResult(status -> {
                writeFence.require(event.workspaceId());
                store.lockPipeline(event.workspaceId(), event.pipelineId());
                count("repeated", store.finish(event.workspaceId(), event.pipelineId(), event.result(),
                        event.repeated(), clock.instant()));
            });
        } catch (RuntimeException failure) {
            // The held alert still goes out when its time is up.
            log.warn("CI alert result failed pipelineId={} exceptionType={}", event.pipelineId(),
                    failure.getClass().getSimpleName());
            count("error", 1);
        }
    }

    @Scheduled(fixedDelayString = "${devflow.notification.ci-alert.sweep-delay:PT5S}")
    public void sweep() {
        if (!policy.hasTables()) {
            return;
        }
        Instant now = clock.instant();
        var due = transaction.execute(status -> {
            store.forgetOldResults(now);
            return store.claimDue(now);
        });
        due.forEach(this::send);
    }

    private void send(Alert alert) {
        try {
            var result = transaction.execute(status -> store.result(alert.workspaceId(), alert.pipelineId()));
            if (result.map(Result::repeated).orElse(false)) {
                transaction.executeWithoutResult(status -> store.delete(alert.eventId()));
                count("repeated", 1);
                return;
            }
            var event = new CiTaskFailedEvent(alert.eventId(), alert.workspaceId(),
                    alert.repositoryId() == null ? alert.workspaceId() : alert.repositoryId(), alert.pipelineId(),
                    alert.taskId(), alert.correlationId(), alert.occurredAt());
            String outcome = alerts.send(event, CiHeldAlertStore.words(result.orElse(null)));
            boolean queued = chat.send(event);
            if ("failure".equals(outcome) || !queued) {
                retry(alert);
                return;
            }
            transaction.executeWithoutResult(status -> store.delete(alert.eventId()));
            count("skipped".equals(outcome) ? "dropped" : result.isPresent() ? "sent" : "timeout", 1);
        } catch (RuntimeException failure) {
            log.warn("CI alert send failed eventId={} exceptionType={}", alert.eventId(),
                    failure.getClass().getSimpleName());
            retry(alert);
        }
    }

    /** A crash before this leaves the alert claimed, and it is due again when the lease ends. */
    private void retry(Alert alert) {
        count("error", 1);
        transaction.executeWithoutResult(status -> store.retry(alert, clock.instant()));
    }

    private void sendNow(CiTaskFailedEvent event) {
        alerts.on(event);
        chat.on(event);
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeWorkspace(WorkspaceDeletedEvent event) {
        if (policy.hasTables()) {
            store.eraseWorkspace(event.workspaceId());
        }
    }

    private void count(String result, int amount) {
        if (amount > 0) {
            metrics.counter("devflow.notification.held_alert", "result", result).increment(amount);
        }
    }
}
