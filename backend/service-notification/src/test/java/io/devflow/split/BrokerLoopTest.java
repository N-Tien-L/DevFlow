package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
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
}
