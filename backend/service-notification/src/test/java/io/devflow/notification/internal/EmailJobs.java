package io.devflow.notification.internal;

import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

/** Runs the background jobs of a started Notification one step at a time. */
public final class EmailJobs {
    private final ApplicationContext service;

    public EmailJobs(ApplicationContext service) {
        this.service = service;
    }

    public boolean sendAlert() {
        return service.getBean(NotificationEmailWorker.class).process(NotificationEmailStore.Queue.IMMEDIATE);
    }

    public boolean sendDigest() {
        return service.getBean(NotificationEmailWorker.class).process(NotificationEmailStore.Queue.DIGEST);
    }

    public boolean claimDigest() {
        return service.getBean(NotificationDigests.class).claimDue();
    }

    public void removeOrphans() {
        service.getBean(NotificationEmailCleanup.class).removeOrphans();
    }

    public void retain() {
        service.getBean(NotificationEmailCleanup.class).retain();
    }

    public void purgeInbox() {
        service.getBean(NotificationCleanup.class).purge();
    }

    /** Three failures open the breaker for a minute of real time. */
    public void closeBreaker() {
        Object breaker = ReflectionTestUtils.getField(service.getBean(NotificationEmailSender.class), "breaker");
        ReflectionTestUtils.invokeMethod(breaker, "reset");
    }

    /** {@code Type.method} of everything that runs on a timer. */
    public List<String> registered() {
        return service.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().stream()
                .map(task -> task.getTask().getRunnable().toString())
                .map(name -> name.substring(name.lastIndexOf('.', name.lastIndexOf('.') - 1) + 1)).sorted().toList();
    }

    /** The jobs run once when the service starts. Waits until that is over. */
    public void awaitFirstRuns() throws InterruptedException {
        var pool = service.getBean("notificationEmailExecutor", ThreadPoolTaskExecutor.class).getThreadPoolExecutor();
        for (int tries = 0; tries < 200 && pool.getCompletedTaskCount() < 3; tries++) {
            Thread.sleep(25);
        }
    }
}
