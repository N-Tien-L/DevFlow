package io.devflow.notification.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;

/**
 * Chat webhooks of split Notification. The monolith finds its own beans by scanning.
 *
 * <p>Everything depends on one setting, the file with the encryption key. The overlay that sets it also gives the
 * service its way out. Without a usable key nothing can be stored, tested, queued or sent, and the API says so.
 */
@Import({ChatWebhookController.class, ChatWebhookService.class, ChatWebhookStore.class, ChatWebhookCipher.class,
        ChatWebhookCleanup.class})
class ChatWebhookOwnerConfiguration {
    private static final String KEY_FILE = "devflow.notification.webhooks.key-file";
    private static final Duration DNS_DEADLINE = Duration.ofSeconds(5);

    static class KeyConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return new Settings(key(context.getEnvironment())).available();
        }
    }

    /** The key comes from its file only and the host list is not a choice, whatever else is configured. */
    private static final class Settings extends NotificationWebhookProperties {
        private final String key;

        Settings(String key) {
            this.key = key;
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public boolean isHostAllowListEnabled() {
            return true;
        }

        @Override
        public boolean available() {
            return ChatWebhookCipher.parseKey(key) != null && getCurrentKeyVersion() >= 1;
        }
    }

    private static String key(Environment environment) {
        String file = environment.getProperty(KEY_FILE);
        try {
            return StringUtils.hasText(file) ? Files.readString(Path.of(file.strip())).strip() : null;
        } catch (IOException | IllegalArgumentException unreadable) {
            return null;
        }
    }

    @Bean
    NotificationWebhookProperties notificationWebhookProperties(Environment environment) {
        var settings = new Settings(key(environment));
        if (!settings.available() && StringUtils.hasText(environment.getProperty(KEY_FILE))) {
            // The inbox and the emails must not stop because of it.
            LoggerFactory.getLogger(ChatWebhookOwnerConfiguration.class)
                    .error("The chat webhook key file is not usable, so chat webhooks are unavailable");
        }
        return settings;
    }

    @Bean(destroyMethod = "close")
    ChatWebhookDnsResolver chatWebhookDnsResolver() {
        return new ChatWebhookDnsResolver(4, DNS_DEADLINE);
    }

    @Bean
    ChatWebhookUrlValidator chatWebhookUrlValidator(NotificationWebhookProperties properties,
            ChatWebhookDnsResolver dns) {
        return new ChatWebhookUrlValidator(properties, dns::resolve);
    }

    @Bean(destroyMethod = "close")
    ChatWebhookHttpClient chatWebhookHttpClient(ChatWebhookUrlValidator validator, ChatWebhookDnsResolver dns) {
        // An open connection would skip the address check of the next message.
        return new ChatWebhookHttpClient(validator, dns, false);
    }

    @Bean
    ChatWebhookRenderer chatWebhookRenderer(ObjectMapper mapper, Environment environment) {
        return new ChatWebhookServiceConfiguration().chatWebhookRenderer(mapper, environment);
    }

    @Bean
    ChatWebhookCircuitBreakerRegistry chatWebhookCircuitBreakerRegistry(MeterRegistry metrics) {
        return new ChatWebhookServiceConfiguration().chatWebhookCircuitBreakerRegistry(metrics);
    }

    @Bean
    ChatWebhookMetrics chatWebhookMetrics(MeterRegistry metrics) {
        return new ChatWebhookServiceConfiguration().chatWebhookMetrics(metrics);
    }

    @Bean
    TransactionOperations chatWebhookTransactions(PlatformTransactionManager transactions) {
        return new ChatWebhookServiceConfiguration().chatWebhookTransactions(transactions);
    }

    @Bean
    ChatWebhookOwnerStore chatWebhookOwnerStore(JdbcTemplate jdbc, Clock clock) {
        return new ChatWebhookOwnerStore(jdbc, clock);
    }

    @Bean
    ChatWebhookOwnerSender chatWebhookOwnerSender(ChatWebhookCipher cipher, ChatWebhookHttpClient client,
            ChatWebhookCircuitBreakerRegistry breakers, ChatWebhookOwnerStore store, NotificationOwnerAnswers owners,
            NotificationRestConfiguration.TestMessageBudget budget) {
        return new ChatWebhookOwnerSender(cipher, client, breakers, store, owners, budget);
    }

    @Bean
    ChatWebhookDeliveryWorker chatWebhookDeliveryWorker(ChatWebhookOwnerStore store, ChatWebhookOwnerSender sender,
            Clock clock, ChatWebhookMetrics metrics, PlatformTransactionManager transactions) {
        return new ChatWebhookDeliveryWorker(store, sender, clock, metrics, transactions);
    }

    @Bean
    ChatWebhookQueue chatWebhookQueue(NotificationWebhookProperties properties, ChatWebhookRenderer renderer,
            ChatWebhookMetrics metrics) {
        return new ChatWebhookQueue(properties.available(), renderer, metrics);
    }

    /** One attempt takes up to 20 seconds, so a normal stop waits for it instead of leaving its outcome unknown. */
    @Bean
    @Conditional(KeyConfigured.class)
    ThreadPoolTaskExecutor chatWebhookExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(ChatWebhookOwnerJobs.THREADS);
        executor.setMaxPoolSize(ChatWebhookOwnerJobs.THREADS);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("notification-webhook-");
        executor.setAcceptTasksAfterContextClose(false);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(25);
        return executor;
    }

    @Bean
    @Conditional(KeyConfigured.class)
    ChatWebhookOwnerJobs chatWebhookOwnerJobs(ChatWebhookDeliveryWorker worker, ChatWebhookOwnerStore store,
            @Qualifier("chatWebhookExecutor") ThreadPoolTaskExecutor executor) {
        return new ChatWebhookOwnerJobs(worker, store, executor);
    }
}
