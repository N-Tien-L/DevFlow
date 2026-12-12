package io.devflow.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class StompSessionCloserTest {

    @Test
    void closesTheSessionsOnItsOwnThreadSoTheCallerReturnsAtOnce() throws Exception {
        UUID userId = UUID.randomUUID();
        StompSessionRegistry registry = mock(StompSessionRegistry.class);
        CompletableFuture<String> closingThread = new CompletableFuture<>();
        when(registry.closeSessions(userId)).thenAnswer(invocation -> {
            closingThread.complete(Thread.currentThread().getName());
            return 1;
        });
        StompSessionCloser closer = new StompSessionCloser(registry);
        try {
            closer.closeSessions(userId, "test");

            assertThat(closingThread.get(5, TimeUnit.SECONDS))
                    .startsWith("auth-stomp-close-")
                    .isNotEqualTo(Thread.currentThread().getName());
        } finally {
            closer.destroy();
        }
    }
}
