package io.devflow.config;

import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * The scheduler that fires every {@code @Scheduled} job (T-050, design D2).
 *
 * <p>Without a bean named {@code taskScheduler}, Spring's scheduling router finds two {@code TaskScheduler} beans
 * (this one and the STOMP heartbeat scheduler) and would fall back to an anonymous single-thread executor. Naming it
 * {@code taskScheduler} makes the choice explicit. It also means the application has more than one
 * {@code AsyncTaskExecutor}, so Boot no longer routes the STOMP channels to the heartbeat scheduler and the channel
 * pools configured in {@link WebSocketConfig} take effect.
 *
 * <p>Platform threads, pool size 1 by default: the jobs are short JDBC polls that hand slow work to their own
 * bounded pools, and they have always run one at a time. Raising {@code devflow.scheduling.pool-size} needs a
 * cross-job audit first. A fixed-delay or cron job is never scheduled again before its current run ends, so no job
 * overlaps itself. A failed run is logged and the job keeps its schedule.
 */
@Configuration
public class SchedulingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SchedulingConfiguration.class);

    @Bean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler(
            @Value("${devflow.scheduling.pool-size:1}") int poolSize,
            @Value("${devflow.scheduling.await-termination-seconds:30}") int awaitTerminationSeconds) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix("devflow-scheduling-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(awaitTerminationSeconds);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setErrorHandler(SchedulingConfiguration::logJobFailure);
        return scheduler;
    }

    /** Logs where a job failed without its message, which may carry data; the job runs again at its next trigger. */
    private static void logJobFailure(Throwable failure) {
        String origin = Arrays.stream(failure.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("io.devflow."))
                .findFirst()
                .map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber())
                .orElse("unknown");
        Throwable root = failure;
        for (int depth = 0; root.getCause() != null && root.getCause() != root && depth < 32; depth++) {
            root = root.getCause();
        }
        log.error("Scheduled job failed exceptionType={} rootCause={} at={}", failure.getClass().getName(),
                root.getClass().getName(), origin);
    }
}
