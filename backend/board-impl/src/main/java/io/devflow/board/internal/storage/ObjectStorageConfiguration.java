package io.devflow.board.internal.storage;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Configures the S3-compatible or in-memory {@link ObjectStorageClient} and Resilience4j policies (T-067). */
@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class ObjectStorageConfiguration {

    public static final String RESILIENCE_NAME = "objectStorage";

    @Bean
    public ObjectStorageClient objectStorageClient(
            StorageProperties properties,
            ObjectProvider<RetryRegistry> retryRegistryProvider,
            ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistryProvider,
            ObjectProvider<Clock> clockProvider) {
        properties.validate();
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        if (!properties.isEnabled()) {
            return new DisabledObjectStorageClient();
        }
        String mode = properties.getMode() == null ? "s3" : properties.getMode().trim().toLowerCase(Locale.ROOT);
        if ("memory".equals(mode)) {
            return new InMemoryObjectStorageClient(clock);
        }
        if (!"s3".equals(mode)) {
            throw new IllegalArgumentException("Unsupported devflow.storage.mode: " + properties.getMode());
        }

        Retry retry = resolveRetry(retryRegistryProvider);
        CircuitBreaker circuitBreaker = resolveCircuitBreaker(circuitBreakerRegistryProvider);
        return new S3ObjectStorageClient(properties, retry, circuitBreaker, clock);
    }

    private static Retry resolveRetry(ObjectProvider<RetryRegistry> provider) {
        RetryRegistry registry = provider.getIfAvailable();
        if (registry != null) {
            return registry.find(RESILIENCE_NAME)
                    .orElseGet(() -> registry.retry(RESILIENCE_NAME, defaultRetryConfig()));
        }
        return RetryRegistry.of(defaultRetryConfig()).retry(RESILIENCE_NAME);
    }

    private static CircuitBreaker resolveCircuitBreaker(ObjectProvider<CircuitBreakerRegistry> provider) {
        CircuitBreakerRegistry registry = provider.getIfAvailable();
        if (registry != null) {
            return registry.find(RESILIENCE_NAME)
                    .orElseGet(() -> registry.circuitBreaker(RESILIENCE_NAME, defaultCircuitBreakerConfig()));
        }
        return CircuitBreakerRegistry.of(defaultCircuitBreakerConfig()).circuitBreaker(RESILIENCE_NAME);
    }

    private static RetryConfig defaultRetryConfig() {
        return RetryConfig.custom()
                .maxAttempts(3)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(Duration.ofMillis(300), 2.0))
                .retryExceptions(ObjectStorageUnavailableException.class)
                .build();
    }

    private static CircuitBreakerConfig defaultCircuitBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(20)
                .minimumNumberOfCalls(10)
                .failureRateThreshold(50f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(3)
                .ignoreExceptions(ObjectNotFoundException.class, ObjectPreconditionFailedException.class)
                .build();
    }
}
