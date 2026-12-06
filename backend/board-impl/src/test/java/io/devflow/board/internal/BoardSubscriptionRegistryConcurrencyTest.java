package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.security.AuthenticatedSession;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * T-050: inbound STOMP frames run on several channel threads, so a quick resubscribe races the UNSUBSCRIBE of the
 * session's last subscription ({@code sub-0}) against the SUBSCRIBE of the next one ({@code sub-1}). Whatever the
 * interleaving, the new subscription must stay registered, or the outbound interceptor drops every board frame for it.
 */
class BoardSubscriptionRegistryConcurrencyTest {

    private static final int ROUNDS = 20_000;

    @Test
    void aResubscribeRacingTheLastUnsubscribeIsNeverLost() throws Exception {
        BoardSubscriptionRegistry registry = new BoardSubscriptionRegistry();
        AuthenticatedSession identity = new AuthenticatedSession(UUID.randomUUID(), Instant.now().plusSeconds(600));
        BoardSubscription subscription = new BoardSubscription(UUID.randomUUID(), UUID.randomUUID());
        CyclicBarrier start = new CyclicBarrier(2);
        List<Integer> lost = new ArrayList<>();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                String session = "session-" + round;
                registry.register(session, identity, "sub-0", subscription);

                Future<?> unsubscribe = threads.submit(() -> {
                    start.await();
                    registry.unregister(session, "sub-0");
                    return null;
                });
                Future<?> subscribe = threads.submit(() -> {
                    start.await();
                    registry.register(session, identity, "sub-1", subscription);
                    return null;
                });
                unsubscribe.get(5, TimeUnit.SECONDS);
                subscribe.get(5, TimeUnit.SECONDS);

                if (registry.find(session, "sub-1") == null) {
                    lost.add(round);
                }
                registry.unregister(session, "sub-1");
            }
        } finally {
            threads.shutdownNow();
        }

        assertThat(lost).as("rounds whose new subscription was lost").isEmpty();
        assertThat(registry.activeSubscriptionCount()).isZero();
    }
}
