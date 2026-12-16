package io.devflow.notification.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Beans the chat webhook REST slice, renderer, breaker registry and delivery worker need (T-063 Tasks
 * 2.2, 3.2, 4.1–4.3).
 *
 * <p>Split from {@link ChatWebhookTransportConfiguration} so the transport context stays constructible
 * with properties only: these beans need the shared {@link ObjectMapper}, the environment and the
 * application's transaction manager.
 */
@Configuration
class ChatWebhookServiceConfiguration {
    /** T-063 Task 3.2: the renderer reads the public origin, exactly like {@code NotificationEmailSender}. */
    @Bean
    ChatWebhookRenderer chatWebhookRenderer(ObjectMapper objectMapper, Environment environment) {
        return new ChatWebhookRenderer(objectMapper,
                environment.getProperty("devflow.verification.frontend-base-url", "http://localhost:5173"));
    }

    /**
     * Task 4.3: the real per-destination breaker registry, replacing the Wave 2 placeholder, so every
     * admin read and Test response reports the destination's actual state. This single bean is both the
     * neutral {@link ChatWebhookBreakerStateReader} the service depends on and the evicting registry the
     * worker and cleanup use (a second reader bean would make the dependency ambiguous).
     */
    @Bean
    ChatWebhookCircuitBreakerRegistry chatWebhookCircuitBreakerRegistry(MeterRegistry metrics) {
        return new ChatWebhookCircuitBreakerRegistry(metrics, ChatWebhookCircuitBreakerRegistry.MAX_ENTRIES);
    }

    /** Task 4.5: bounded-cardinality counters, timers and the breaker gauge. */
    @Bean
    ChatWebhookMetrics chatWebhookMetrics(MeterRegistry metrics) {
        return new ChatWebhookMetrics(metrics);
    }

    /**
     * The service validates a supplied URL (including DNS) before it opens a transaction, so it needs a
     * transaction scope narrower than a proxy around the whole method would give it.
     */
    @Bean
    TransactionOperations chatWebhookTransactions(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    /** Task 4.2: the worker's claim and completion are separate short transactions. */
    @Bean
    ChatWebhookDeliveryWorker chatWebhookDeliveryWorker(ChatWebhookDeliveryStore store,
            ChatWebhookDeliverySender sender, Clock clock, ChatWebhookMetrics metrics,
            PlatformTransactionManager transactions) {
        return new ChatWebhookDeliveryWorker(store, sender, clock, metrics, transactions);
    }
}