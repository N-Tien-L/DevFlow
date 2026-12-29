package io.devflow.notification.internal;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives {@link ChatWebhookDeliveryWorker} from a dedicated bounded platform pool (T-063 Task 4.2).
 *
 * <p>The scheduled method only hands work to {@code notification-webhook-} threads: two platform
 * threads over a {@link SynchronousQueue} (queue capacity 0), so an excess poll is rejected instead of
 * piling up. Virtual threads are deliberately not used — this pool's size is the back-pressure against
 * slow endpoints (backend skill: bounded pools stay on platform threads). One {@link AtomicBoolean}
 * guard keeps the scheduler from queueing overlapping polls, and {@code @PreDestroy} shuts the pool down
 * cleanly.
 *
 * <p>Gated by {@code devflow.notification.webhooks.worker-enabled} ({@code true} in the main
 * {@code application.yml}, {@code false} in the test profile) so a suite never delivers in the
 * background.
 */
@Component
@ConditionalOnProperty(prefix = "devflow.notification.webhooks", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
class ChatWebhookDeliveryScheduler {
    static final String THREAD_NAME_PREFIX = "notification-webhook-";
    static final int THREADS = 2;

    private static final Logger log = LoggerFactory.getLogger(ChatWebhookDeliveryScheduler.class);

    private final ChatWebhookDeliveryWorker worker;
    private final NotificationWebhookProperties properties;
    private final ThreadPoolExecutor executor;
    private final AtomicBoolean busy = new AtomicBoolean();

    @Autowired
    ChatWebhookDeliveryScheduler(ChatWebhookDeliveryWorker worker, NotificationWebhookProperties properties) {
        this(worker, properties, new ThreadPoolExecutor(THREADS, THREADS, 0L, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + "worker");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy()));
    }

    /** Test seam: an explicit pool so a unit test can assert the rejection path. */
    ChatWebhookDeliveryScheduler(ChatWebhookDeliveryWorker worker, NotificationWebhookProperties properties,
            ThreadPoolExecutor executor) {
        this.worker = worker;
        this.properties = properties;
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${devflow.notification.webhooks.poll-ms:5000}")
    public void poll() {
        if (!properties.isWorkerEnabled()) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    worker.processBatch();
                } catch (RuntimeException exception) {
                    // A failed poll is retried on the next tick; never log a payload or a target.
                    log.warn("Chat webhook delivery poll failed exceptionType={}",
                            exception.getClass().getSimpleName());
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException exception) {
            // Both threads are busy: the next tick picks the work up again.
            busy.set(false);
        }
    }

    /** Exposed for the wiring test: the pool must stay bounded and use platform threads. */
    int poolSize() {
        return executor.getMaximumPoolSize();
    }

    boolean isBusy() {
        return busy.get();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
