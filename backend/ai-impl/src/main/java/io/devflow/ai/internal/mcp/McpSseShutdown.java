package io.devflow.ai.internal.mcp;

import io.modelcontextprotocol.server.transport.WebMvcSseServerTransportProvider;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Ends open MCP SSE streams when the application stops, before the web server's graceful shutdown drains requests.
 *
 * <p>An SSE stream is an HTTP request that never finishes by itself. Left open, it holds Boot's graceful shutdown for
 * the whole phase timeout (30 s) on every stop or deploy (T-050). The phase is just above
 * {@link WebServerGracefulShutdownLifecycle#SMART_LIFECYCLE_PHASE}, so this stops first: the transport refuses new
 * sessions and completes the open streams, and MCP clients reconnect to another instance or after the restart.
 */
@Component
public class McpSseShutdown implements SmartLifecycle {

    static final int PHASE = WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE + 1;
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);
    private static final Logger log = LoggerFactory.getLogger(McpSseShutdown.class);

    private final ObjectProvider<WebMvcSseServerTransportProvider> transport;
    private volatile boolean running;

    public McpSseShutdown(ObjectProvider<WebMvcSseServerTransportProvider> transport) {
        this.transport = transport;
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        WebMvcSseServerTransportProvider provider = transport.getIfAvailable();
        if (provider == null) {
            return;
        }
        try {
            provider.closeGracefully().block(CLOSE_TIMEOUT);
            log.info("Closed open MCP SSE streams before the web server drain");
        } catch (RuntimeException e) {
            log.warn("Could not close every MCP SSE stream on shutdown: {}", e.getClass().getSimpleName());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }
}
