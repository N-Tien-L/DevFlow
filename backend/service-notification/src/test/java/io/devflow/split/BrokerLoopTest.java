package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

class BrokerLoopTest {
    @Test
    void closingWaitsForAWorkerThatABlockedQueryKeepsBusy() throws Exception {
        // Like a socket read, this wait ignores the interrupt.
        long until = System.nanoTime() + Duration.ofSeconds(6).toNanos();
        var worker = Thread.ofPlatform().daemon(true).start(() -> {
            while (System.nanoTime() < until) {
                Thread.interrupted();
                LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
            }
        });
        BrokerLoop.stopping(worker).close();
        assertFalse(worker.isAlive());
        assertTrue(System.nanoTime() >= until);
    }

    @Test
    void aDeliveryThatAShutdownInterruptsKeepsItsAttempts() throws Exception {
        var store = mock(JdbcSplitTransportStore.class);
        var event = new SplitEventEnvelope(UUID.randomUUID(), "git.commit_linked", 1, Instant.now(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "gitci", "board", 1, "{}");
        when(store.recordConsumerFailure(eq("board"), eq(event), any())).thenReturn(ConsumerDeliveryOutcome.QUARANTINED);
        BrokerLoop.Handler failing = (delivered, now) -> {
            throw new IllegalStateException("Owner read unavailable");
        };
        try {
            Thread.currentThread().interrupt();
            assertEquals(ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK, BrokerLoop.deliver("board", store, failing, event));
        } finally {
            Thread.interrupted();
        }
        verify(store, never()).recordConsumerFailure(any(), any(), any());

        assertEquals(ConsumerDeliveryOutcome.QUARANTINED, BrokerLoop.deliver("board", store, failing, event));
    }
}
