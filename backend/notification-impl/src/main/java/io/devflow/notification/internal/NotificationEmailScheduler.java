package io.devflow.notification.internal;

import io.devflow.notification.internal.NotificationEmailStore.Queue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "devflow.notification.email", name = "enabled", havingValue = "true")
class NotificationEmailScheduler {
    private static final Logger log = LoggerFactory.getLogger(NotificationEmailScheduler.class);
    private static final int BATCH = 20;

    private final TaskExecutor executor;
    private final NotificationEmailWorker worker;
    private final NotificationDigests digests;
    private final AtomicBoolean immediateBusy = new AtomicBoolean();
    private final AtomicBoolean digestBusy = new AtomicBoolean();
    private final AtomicBoolean scanBusy = new AtomicBoolean();

    NotificationEmailScheduler(@Qualifier("notificationEmailExecutor") TaskExecutor executor,
            NotificationEmailWorker worker, NotificationDigests digests) {
        this.executor = executor;
        this.worker = worker;
        this.digests = digests;
    }

    @Scheduled(fixedDelayString = "${devflow.notification.email.poll-ms:5000}")
    public void dispatch() {
        submit(immediateBusy, () -> worker.process(Queue.IMMEDIATE));
        submit(digestBusy, () -> worker.process(Queue.DIGEST));
    }

    @Scheduled(fixedDelayString = "${devflow.notification.email.digest-poll-ms:60000}")
    public void scheduleDigests() {
        submit(scanBusy, digests::claimDue);
    }

    private void submit(AtomicBoolean busy, BooleanSupplier process) {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    for (int count = 0; count < BATCH && process.getAsBoolean(); count++) {
                        // Claim work one job at a time so the leases only cover active workers.
                    }
                } catch (RuntimeException failure) {
                    log.warn("Notification email queue processing failed");
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException exception) {
            busy.set(false);
        }
    }
}
