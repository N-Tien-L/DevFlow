package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * T-063 Task 4.3: per-destination circuit breaker registry.
 *
 * <p>Proves the tuning copied from {@code NotificationEmailSender.java:83-92}, that permanent
 * rejections (4xx), redirects and blocked targets never count as breaker failures — only timeouts,
 * network/DNS errors, 408, 429 and 5xx do — and that the registry never holds its lock while a
 * destination call runs (T-050: no blocking I/O under a monitor).
 */
class ChatWebhookCircuitBreakerRegistryTest {
    private static final UUID FIRST = UUID.fromString("4a630000-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("4a630000-0000-4000-8000-000000000002");

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final ChatWebhookCircuitBreakerRegistry registry = new ChatWebhookCircuitBreakerRegistry(metrics, 1000);
    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void cleanup() {
        open.forEach(resource -> {
            try {
                resource.close();
            } catch (Exception ignored) {
                // Closing a test resource never fails a delivery outcome.
            }
        });
    }

    private static ChatWebhookHttpClient.Outcome sent() {
        return new ChatWebhookHttpClient.Outcome(200, ChatWebhookHttpClient.SENT, false, null);
    }

    private static ChatWebhookHttpClient.Outcome upstream(int status) {
        return new ChatWebhookHttpClient.Outcome(status, ChatWebhookHttpClient.UPSTREAM_FAILED, false, null);
    }

    private static ChatWebhookHttpClient.Outcome rejected(int status) {
        return new ChatWebhookHttpClient.Outcome(status, ChatWebhookHttpClient.REJECTED, false, null);
    }

    private static ChatWebhookHttpClient.Outcome redirect(int status) {
        return new ChatWebhookHttpClient.Outcome(status, ChatWebhookHttpClient.REDIRECT_BLOCKED, true, null);
    }

    private void fail(UUID destination, int times) {
        for (int attempt = 0; attempt < times; attempt++) {
            registry.execute(destination, () -> upstream(503));
        }
    }

    @Test
    void opensAfterTheConfiguredThresholdAndRefusesFurtherCalls() {
        fail(FIRST, 2);
        assertThat(registry.state(FIRST)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);

        fail(FIRST, 1);
        assertThat(registry.state(FIRST)).isEqualTo("OPEN");

        var rejectedCall = registry.execute(FIRST, ChatWebhookCircuitBreakerRegistryTest::sent);
        assertThat(rejectedCall.permitted()).isFalse();
        assertThat(rejectedCall.outcome()).isNull();
    }

    @Test
    void twoDestinationsKeepIndependentBreakerStates() {
        fail(FIRST, 3);

        assertThat(registry.state(FIRST)).isEqualTo("OPEN");
        assertThat(registry.state(SECOND)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
        var healthy = registry.execute(SECOND, ChatWebhookCircuitBreakerRegistryTest::sent);
        assertThat(healthy.permitted()).isTrue();
        assertThat(healthy.outcome().outcome()).isEqualTo(ChatWebhookHttpClient.SENT);
        // A healthy destination stays closed below the minimum-call window while its neighbour is open.
        fail(SECOND, 1);
        assertThat(registry.state(SECOND)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
    }

    @Test
    void permanentRejectionsRedirectsAndBlockedTargetsNeverTripTheBreaker() {
        for (int attempt = 0; attempt < 6; attempt++) {
            registry.execute(FIRST, () -> rejected(410));
            registry.execute(FIRST, () -> redirect(302));
            registry.execute(FIRST, () -> new ChatWebhookHttpClient.Outcome(0,
                    ChatWebhookHttpClient.TARGET_BLOCKED, false, null));
        }
        assertThat(registry.state(FIRST)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
    }

    @Test
    void timeoutsRateLimitsAndServerErrorsDoTripTheBreaker() {
        int[] statuses = {408, 429, 503};
        for (int status : statuses) {
            UUID destination = UUID.fromString("4a630000-0000-4000-8000-0000000000" + (10 + status % 10));
            for (int attempt = 0; attempt < 3; attempt++) {
                registry.execute(destination, () -> upstream(status));
            }
            assertThat(registry.state(destination)).as("status %s", status).isEqualTo("OPEN");
        }
        UUID network = UUID.fromString("4a630000-0000-4000-8000-000000000099");
        for (int attempt = 0; attempt < 3; attempt++) {
            registry.execute(network, () -> new ChatWebhookHttpClient.Outcome(0,
                    ChatWebhookHttpClient.NETWORK_FAILED, false, new IllegalStateException("SocketTimeoutException")));
        }
        assertThat(registry.state(network)).isEqualTo("OPEN");
    }

    @Test
    void evictionReturnsTheDestinationToACleanClosedState() {
        fail(FIRST, 3);
        assertThat(metrics.get("devflow.notification.webhook.breaker.open").gauge().value()).isEqualTo(1.0);

        registry.evict(FIRST);

        assertThat(registry.state(FIRST)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
        assertThat(metrics.get("devflow.notification.webhook.breaker.open").gauge().value()).isZero();
        // Recreating the same destination id starts a fresh, closed breaker.
        assertThat(registry.execute(FIRST, ChatWebhookCircuitBreakerRegistryTest::sent).permitted()).isTrue();
        assertThat(registry.state(FIRST)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
    }

    @Test
    void theRegistryIsLruBoundedAndTheGaugeHasNoDestinationTag() {
        var boundedMetrics = new SimpleMeterRegistry();
        var bounded = new ChatWebhookCircuitBreakerRegistry(boundedMetrics, 2);
        UUID third = UUID.fromString("4a630000-0000-4000-8000-000000000003");
        fail(bounded, FIRST, 3);
        bounded.execute(SECOND, ChatWebhookCircuitBreakerRegistryTest::sent);
        bounded.execute(third, ChatWebhookCircuitBreakerRegistryTest::sent);

        assertThat(bounded.size()).isEqualTo(2);
        var gauge = boundedMetrics.get("devflow.notification.webhook.breaker.open");
        assertThat(gauge.gauge().getId().getTags()).isEmpty();
        assertThat(gauge.gauge().value()).isZero();
    }

    @Test
    void aDestinationCallRunsWithoutTheRegistryLockSoOtherDestinationsProgress() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var otherCallFinished = new AtomicReference<ChatWebhookCircuitBreakerRegistry.Attempt>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            open.add(executor::shutdownNow);
            Future<?> blocked = executor.submit(() -> registry.execute(FIRST, () -> {
                entered.countDown();
                await(release);
                return sent();
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            // While the first call is blocked, registry lookups, evictions and other calls must not wait.
            Future<?> other = executor.submit(() -> {
                otherCallFinished.set(registry.execute(SECOND, ChatWebhookCircuitBreakerRegistryTest::sent));
                registry.evict(UUID.fromString("4a630000-0000-4000-8000-0000000000ff"));
                assertThat(registry.state(FIRST)).isIn("CLOSED", "OPEN", "HALF_OPEN");
                return null;
            });
            other.get(5, TimeUnit.SECONDS);
            assertThat(otherCallFinished.get()).isNotNull();
            assertThat(otherCallFinished.get().permitted()).isTrue();

            release.countDown();
            blocked.get(5, TimeUnit.SECONDS);
        }
    }

    private static void fail(ChatWebhookCircuitBreakerRegistry target, UUID destination, int times) {
        for (int attempt = 0; attempt < times; attempt++) {
            target.execute(destination, () -> upstream(503));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
