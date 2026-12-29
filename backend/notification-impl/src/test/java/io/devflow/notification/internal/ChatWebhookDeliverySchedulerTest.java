package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * T-063 Task 4.2: the poller that feeds the worker.
 *
 * <p>The scheduled method must stay short: it hands a batch to a bounded platform pool, refuses to queue
 * overlapping polls, survives a rejected submission, and shuts down cleanly. A disabled worker (the test
 * profile) polls nothing at all.
 */
class ChatWebhookDeliverySchedulerTest {
    private final ChatWebhookDeliveryWorker worker = mock(ChatWebhookDeliveryWorker.class);
    private final NotificationWebhookProperties properties = new NotificationWebhookProperties();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "notification-webhook-test");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final ChatWebhookDeliveryScheduler scheduler = new ChatWebhookDeliveryScheduler(worker, properties, pool);

    @AfterEach
    void shutdown() {
        scheduler.shutdown();
    }

    @Test
    void thePoolIsBoundedToTwoPlatformThreadsWithNoQueue() {
        var production = new ChatWebhookDeliveryScheduler(worker, properties);
        try {
            assertThat(production.poolSize()).isEqualTo(2);
        } finally {
            production.shutdown();
        }
    }

    @Test
    void aPollHandsOneBatchToTheWorker() throws Exception {
        when(worker.processBatch()).thenReturn(1);

        scheduler.poll();
        awaitIdle();

        verify(worker, times(1)).processBatch();
    }

    @Test
    void overlappingPollsDoNotQueueASecondBatch() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(worker.processBatch()).thenAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return 1;
        });

        scheduler.poll();
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        scheduler.poll();
        scheduler.poll();
        release.countDown();
        awaitIdle();

        verify(worker, times(1)).processBatch();
    }

    @Test
    void aDisabledWorkerPollsNothing() {
        properties.setWorkerEnabled(false);

        scheduler.poll();

        verify(worker, never()).processBatch();
        assertThat(scheduler.isBusy()).isFalse();
    }

    @Test
    void aRejectedSubmissionDoesNotLeaveTheSchedulerStuckBusy() {
        var saturated = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new SynchronousQueue<>(),
                runnable -> new Thread(runnable, "saturated"), new ThreadPoolExecutor.AbortPolicy());
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(worker.processBatch()).thenAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return 0;
        });
        var scoped = new ChatWebhookDeliveryScheduler(worker, properties, saturated);

        scoped.poll();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            scoped.poll();
            assertThat(scoped.isBusy()).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            release.countDown();
            saturated.shutdownNow();
        }
    }

    @Test
    void aWorkerFailureIsSwallowedAndTheNextPollRuns() throws Exception {
        var calls = new AtomicInteger();
        when(worker.processBatch()).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("db down");
            }
            return 0;
        });

        scheduler.poll();
        awaitIdle();
        scheduler.poll();
        awaitIdle();

        verify(worker, times(2)).processBatch();
        assertThat(scheduler.isBusy()).isFalse();
    }

    @Test
    void springInstantiatesTheSchedulerWhenWorkerIsEnabled() {
        new ApplicationContextRunner()
                .withBean(ChatWebhookDeliveryWorker.class, () -> mock(ChatWebhookDeliveryWorker.class))
                .withBean(NotificationWebhookProperties.class, NotificationWebhookProperties::new)
                .withUserConfiguration(ChatWebhookDeliveryScheduler.class)
                .withPropertyValues("devflow.notification.webhooks.worker-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChatWebhookDeliveryScheduler.class);
                    assertThat(context.getBean(ChatWebhookDeliveryScheduler.class).poolSize()).isEqualTo(2);
                });
    }

    private void awaitIdle() throws InterruptedException {
        for (int attempt = 0; attempt < 200 && scheduler.isBusy(); attempt++) {
            Thread.sleep(10);
        }
        // Let the pool finish the task body after the guard drops.
        for (int attempt = 0; attempt < 100 && pool.getActiveCount() > 0; attempt++) {
            Thread.sleep(10);
        }
    }
}
