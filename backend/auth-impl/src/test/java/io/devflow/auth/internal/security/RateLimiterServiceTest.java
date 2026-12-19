package io.devflow.auth.internal.security;

import io.devflow.auth.internal.exception.RateLimitExceededException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimiterServiceTest {

    @Test
    void tryConsumeReturnsFalseWithoutThrowingWhenExhausted() {
        RateLimitProperties props = new RateLimitProperties();
        RateLimitProperties.Policy policy = new RateLimitProperties.Policy();
        policy.setCapacity(2);
        policy.setPeriod(Duration.ofHours(1));
        props.getPolicies().put("test-budget", policy);

        RateLimiterService limiter = new RateLimiterService(props);

        assertThat(limiter.tryConsume("test-budget", "alice@devflow.io")).isTrue();
        assertThat(limiter.tryConsume("test-budget", "alice@devflow.io")).isTrue();
        assertThat(limiter.tryConsume("test-budget", "alice@devflow.io")).isFalse();
        assertThat(limiter.tryConsume("test-budget", "bob@devflow.io")).isTrue();

        assertThatThrownBy(() -> limiter.checkRateLimit("test-budget", "alice@devflow.io"))
                .isInstanceOf(RateLimitExceededException.class);
    }
}
