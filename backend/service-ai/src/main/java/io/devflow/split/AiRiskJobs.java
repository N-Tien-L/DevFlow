package io.devflow.split;

import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.DeadlineRiskScanJob;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.ai.internal.risk.RiskDataPurgeJob;
import io.devflow.split.ai.AiRiskStore;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** The only timers of AI. They use rules and no AI provider, so a run costs nothing. */
@EnableScheduling
@Import({DeadlineRiskRules.class, DeadlineRiskScanJob.class, RiskDataPurgeJob.class})
class AiRiskJobs {

    /** Each job hands its run to its own thread, so one thread is enough to start both. */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ai-job-");
        return scheduler;
    }

    @Bean
    RiskData.Ci riskCiStates(AiOwnerReads reads) {
        return reads::failingCi;
    }

    @Bean
    AiRiskStore aiRiskStore(DataSource data, AiOwnerReads reads) {
        return new AiRiskStore(data, new JdbcSplitTransportStore(data, null), reads::workspaceExists, Clock.systemUTC());
    }
}
