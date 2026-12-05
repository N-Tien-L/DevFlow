package io.devflow.ai.internal.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.server.transport.WebMvcSseServerTransportProvider;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import reactor.core.publisher.Mono;

class McpSseShutdownTest {

    @Test
    void stopsBeforeTheWebServerDrainsRequests() {
        // SmartLifecycle beans stop in descending phase order.
        assertThat(McpSseShutdown.PHASE).isGreaterThan(WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void stopClosesTheOpenStreams() {
        WebMvcSseServerTransportProvider provider = mock(WebMvcSseServerTransportProvider.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(provider.closeGracefully()).thenReturn(Mono.fromRunnable(() -> closed.set(true)));
        ObjectProvider<WebMvcSseServerTransportProvider> transport = mock(ObjectProvider.class);
        when(transport.getIfAvailable()).thenReturn(provider);
        McpSseShutdown shutdown = new McpSseShutdown(transport);

        shutdown.start();
        assertThat(shutdown.isRunning()).isTrue();
        shutdown.stop();

        verify(provider).closeGracefully();
        assertThat(closed).isTrue();
        assertThat(shutdown.isRunning()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFailedCloseDoesNotBreakShutdownAndNoTransportIsANoOp() {
        WebMvcSseServerTransportProvider provider = mock(WebMvcSseServerTransportProvider.class);
        when(provider.closeGracefully()).thenReturn(Mono.error(new IllegalStateException("socket gone")));
        ObjectProvider<WebMvcSseServerTransportProvider> failing = mock(ObjectProvider.class);
        when(failing.getIfAvailable()).thenReturn(provider);
        new McpSseShutdown(failing).stop();

        ObjectProvider<WebMvcSseServerTransportProvider> absent = mock(ObjectProvider.class);
        new McpSseShutdown(absent).stop();
    }
}
