package io.devflow.notification.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({NotificationProperties.class, NotificationWebhookProperties.class,
        NotificationPushProperties.class})
public class NotificationConfiguration {
    @Bean("notificationEmailExecutor")
    ThreadPoolTaskExecutor notificationEmailExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(3);
        executor.setMaxPoolSize(3);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("notification-email-");
        executor.setAcceptTasksAfterContextClose(false);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(35);
        return executor;
    }

    /** Bounded platform-thread pool for post-commit Expo Push delivery (T-050 back-pressure). */
    @Bean("notificationPushExecutor")
    ThreadPoolTaskExecutor notificationPushExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("notif-push-");
        executor.setAcceptTasksAfterContextClose(false);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        return executor;
    }
}
