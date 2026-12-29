package io.devflow.board.internal;

import java.util.Map;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Bounded platform-thread pool for after-commit object-storage deletion dispatch (T-067, T-050).
 *
 * <p>Kept private to the Board module (not exposed as an {@code Executor} bean) so STOMP and Boot defaults
 * remain unchanged while bounding outbound storage cleanup concurrency to at most 4 platform threads.
 */
@Component
public class AttachmentCleanupExecutor implements DisposableBean {

    private final ThreadPoolTaskExecutor executor;

    public AttachmentCleanupExecutor() {
        this.executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("devflow-storage-cleanup-");
        executor.setTaskDecorator(mdcPropagatingDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
    }

    public boolean submit(Runnable task) {
        try {
            executor.execute(task);
            return true;
        } catch (TaskRejectedException ignored) {
            return false;
        }
    }

    @Override
    public void destroy() {
        executor.shutdown();
    }

    private static TaskDecorator mdcPropagatingDecorator() {
        return runnable -> {
            Map<String, String> context = MDC.getCopyOfContextMap();
            return () -> {
                if (context != null) {
                    MDC.setContextMap(context);
                }
                try {
                    runnable.run();
                } finally {
                    MDC.clear();
                }
            };
        };
    }
}
