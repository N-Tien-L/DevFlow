package io.devflow.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class StompSessionCloserTest {

    @Test
    void reportsWorkerFailureWithoutLeakingIdentifiersOrExceptionMessage(CapturedOutput output) {
        UUID owner = UUID.randomUUID();
        StompSessionRegistry registry = mock(StompSessionRegistry.class);
        when(registry.closeSessions(owner)).thenThrow(new IllegalStateException("private socket fixture detail"));
        StompSessionCloser closer = new StompSessionCloser(registry);
        try {
            closer.closeSessions(owner, "MFA activation");
        } finally {
            closer.destroy();
        }
        assertThat(output).contains("STOMP session cleanup failed")
                .doesNotContain(owner.toString(), "private socket fixture detail");
    }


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
