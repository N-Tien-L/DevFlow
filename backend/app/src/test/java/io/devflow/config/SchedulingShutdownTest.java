package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * T-050 (spec "Container stop while a job runs"): stopping the application lets a running scheduled run finish within
 * {@code devflow.scheduling.await-termination-seconds} instead of interrupting it. Compose's stop_grace_period leaves
 * room for that wait.
 */
class SchedulingShutdownTest {

    @Test
    void aRunningJobFinishesBeforeTheSchedulerShutsDown() throws Exception {
        ThreadPoolTaskScheduler scheduler = new SchedulingConfiguration().taskScheduler(1, 5);
        scheduler.initialize();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        AtomicBoolean interrupted = new AtomicBoolean();

        scheduler.schedule(() -> {
            started.countDown();
            try {
                Thread.sleep(500);
                finished.set(true);
            } catch (InterruptedException e) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
        }, Instant.now());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        scheduler.destroy();

        assertThat(interrupted).as("the run was interrupted by shutdown").isFalse();
        assertThat(finished).as("the run finished before shutdown returned").isTrue();
    }

    @Test
    void withoutAnAwaitTheSchedulerDoesNotWaitButStillDoesNotInterrupt() throws Exception {
        // The app test yml sets the await to 0 so test contexts close quickly.
        ThreadPoolTaskScheduler scheduler = new SchedulingConfiguration().taskScheduler(1, 0);
        scheduler.initialize();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();

        scheduler.schedule(() -> {
            started.countDown();
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException e) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            } finally {
                done.countDown();
            }
        }, Instant.now());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        long before = System.nanoTime();
        scheduler.destroy();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before)).isLessThan(1_000);
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(interrupted).isFalse();
    }
}
