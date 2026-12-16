package io.devflow.notification.internal;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the chat webhook safety components (T-063, design D5/D6/D6a).
 *
 * <p>The DNS resolver and the HTTP client are plain classes with explicit test seams, so they are built
 * here rather than discovered by component scanning. Both own bounded thread pools and are shut down
 * through their {@code close()} method when the context stops. Service-side beans live in
 * {@link ChatWebhookServiceConfiguration} so this context stays usable with properties only.
 */
@Configuration
class ChatWebhookTransportConfiguration {
    private static final Duration DNS_DEADLINE = Duration.ofSeconds(5);
    private static final int DNS_SLOTS = 4;

    @Bean(destroyMethod = "close")
    ChatWebhookDnsResolver chatWebhookDnsResolver() {
        return new ChatWebhookDnsResolver(DNS_SLOTS, DNS_DEADLINE);
    }

    @Bean
    ChatWebhookUrlValidator chatWebhookUrlValidator(NotificationWebhookProperties properties,
            ChatWebhookDnsResolver chatWebhookDnsResolver) {
        return new ChatWebhookUrlValidator(properties, chatWebhookDnsResolver::resolve);
    }

    @Bean(destroyMethod = "close")
    ChatWebhookHttpClient chatWebhookHttpClient(ChatWebhookUrlValidator chatWebhookUrlValidator,
            ChatWebhookDnsResolver chatWebhookDnsResolver) {
        return new ChatWebhookHttpClient(chatWebhookUrlValidator, chatWebhookDnsResolver);
    }
}
