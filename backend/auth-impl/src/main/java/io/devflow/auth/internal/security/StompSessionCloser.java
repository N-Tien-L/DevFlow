package io.devflow.auth.internal.security;

import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Closes a user's open STOMP sockets off the calling thread.
 *
 * <p>Sign-out-everywhere runs from an after-commit callback, and a transaction releases its pooled connection only
 * after those callbacks return. Sending close frames inline would hold the connection while a stalled client is
 * written to (T-050 design D9). The user's token version is already bumped and their revocation entry evicted when
 * this runs, so frames on a socket that is still closing are refused by the outbound session check.
 *
 * <p>A small bounded pool on platform threads (WebSocket sends can block); when it is saturated, the caller closes
 * the sockets itself rather than dropping the request.
 */
@Component
public class StompSessionCloser implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(StompSessionCloser.class);

    private final StompSessionRegistry registry;
    private final ThreadPoolTaskExecutor executor;

    public StompSessionCloser(StompSessionRegistry registry) {
        this.registry = registry;
        this.executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("auth-stomp-close-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(256);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.initialize();
    }

    /**
     * Closes every open STOMP socket of the user on this instance, asynchronously.
     *
     * @param reason short log context, such as "password reset"; never user data
     */
    public void closeSessions(UUID userId, String reason) {
        executor.execute(() -> {
            try {
                int closed = registry.closeSessions(userId);
                if (closed > 0) {
                    log.info("Closed {} open STOMP sessions of user {} after {}", closed, userId, reason);
                }
            } catch (RuntimeException failure) {
                log.warn("STOMP session cleanup failed after {}", reason);
            }
        });
    }

    @Override
    public void destroy() {
        executor.shutdown();
    }
}
