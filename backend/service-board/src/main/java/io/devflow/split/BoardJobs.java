package io.devflow.split;

import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Scheduling for split Board. Only beans listed in {@code BoardRestConfiguration} can register a job: the
 * recurring scheduler, the draft receipt purge, the attachment deletion worker and the sweep of expired
 * uploads. The account worker is not listed.
 *
 * <p>Two threads: deletion is the one job that calls storage and it never overlaps itself, so a slow storage
 * holds one thread and the other jobs keep their schedule on the second.
 */
@EnableScheduling
class BoardJobs {
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("board-job-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }

    @Bean
    BoardJobAccess boardJobAccess(Environment env, JdbcTemplate jdbc) {
        byte[] key = SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty(
                "devflow.split.internal-secret-file", System.getenv("SPLIT_INTERNAL_SECRET_FILE")));
        ScopedReads reads = key == null ? null : new ScopedReads("board", key, owner ->
                env.getProperty("devflow.split." + owner + "-reads-url", "http://" + owner + ":8083"));
        return new BoardJobAccess(reads, jdbc);
    }
}
