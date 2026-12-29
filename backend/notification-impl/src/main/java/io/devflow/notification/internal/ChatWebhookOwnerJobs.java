package io.devflow.notification.internal;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Sends queued chat messages on a few threads of its own, so that a slow receiver holds one of them and neither the
 * consumer nor the emails. {@link ChatWebhookOwnerStore#claim} keeps two threads away from the same webhook.
 */
class ChatWebhookOwnerJobs {
    static final int THREADS = 4;
    private static final int BATCH = 20;
    private static final Logger log = LoggerFactory.getLogger(ChatWebhookOwnerJobs.class);

    private final ChatWebhookDeliveryWorker worker;
    private final ChatWebhookOwnerStore store;
    private final TaskExecutor executor;
    private final AtomicInteger running = new AtomicInteger();
    private volatile boolean stopping;

    ChatWebhookOwnerJobs(ChatWebhookDeliveryWorker worker, ChatWebhookOwnerStore store, TaskExecutor executor) {
        this.worker = worker;
        this.store = store;
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${devflow.notification.webhooks.poll-ms:5000}")
    public void deliver() {
        int needed = stopping ? 0 : store.webhooksDue(THREADS);
        for (int count = 0; count < needed; count++) {
            if (running.incrementAndGet() > THREADS || !started()) {
                running.decrementAndGet();
                return;
            }
        }
    }

    private boolean started() {
        try {
            executor.execute(this::drain);
            return true;
        } catch (RejectedExecutionException full) {
            return false;
        }
    }

    private void drain() {
        try {
            for (int count = 0; count < BATCH && !stopping && worker.process(); count++) {
                // One claim at a time, so a lease only covers a message that is being sent.
            }
        } catch (RuntimeException failure) {
            log.warn("Chat webhook delivery failed exceptionType={}", failure.getClass().getSimpleName());
        } finally {
            running.decrementAndGet();
        }
    }

    /** A message that is being sent may finish. No other one is started. */
    @EventListener(ContextClosedEvent.class)
    public void stop() {
        stopping = true;
    }
}
