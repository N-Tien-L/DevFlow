package io.devflow.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import java.net.URI;
import java.util.List;

/**
 * Shared STOMP-over-WebSocket transport (endpoint /ws) backing the two real-time paths
 * in ARCHITECTURE.md Section 5: the chat WebSocket gateway (handled by the AI module)
 * and live board sync (handled by the Board module). This class only wires the shared
 * broker — message handling lives in the owning modules.
 *
 * <p>Conventions: clients SEND to /app/*; they SUBSCRIBE to /topic/* for shared streams (board sync) and to
 * /user/queue/* for frames meant only for them (notifications, AI chat replies). Only the server publishes to
 * /topic and /queue; each owning module guards its destinations with an inbound interceptor.
 *
 * <p>Frame order per session is deliberately NOT forced. With {@code setPreserveReceiveOrder(true)}, Spring 6.2's
 * UserDestinationMessageHandler fails with "Expected mutable SimpMessageHeaderAccessor" as soon as a user has
 * several sessions (board sync, notifications and chat each open one), dropping the message for every session
 * after the first. Chat chunks carry a {@code seq} and the client reassembles them instead;
 * {@code ChatStompIntegrationTest} covers the multi-session case.
 *
 * <p>Threads (T-050): client frames are handled on the inbound and outbound channel pools configured below (4-8
 * threads each), and heartbeats on {@code webSocketHeartbeatScheduler}. Those pools take effect only because the
 * application has more than one {@code AsyncTaskExecutor} ({@link SchedulingConfiguration} adds the job scheduler);
 * with a single one, Boot routes both channels to it. {@code SchedulingAndStompThreadingIntegrationTest} pins this.
 *
 * <p>Board topic authorization and STOMP JWT authentication are installed by their owning
 * modules through ordered {@link WebSocketMessageBrokerConfigurer} implementations.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final List<String> allowedOrigins;
    private final ThreadPoolTaskScheduler heartbeatScheduler;

    public WebSocketConfig(
            @Value("${devflow.websocket.allowed-origins:http://localhost:5173,http://localhost:3000}")
                    List<String> allowedOrigins,
            @Qualifier("webSocketHeartbeatScheduler") ThreadPoolTaskScheduler heartbeatScheduler) {
        this.allowedOrigins = allowedOrigins.stream().map(String::trim).filter(StringUtils::hasText).toList();
        this.heartbeatScheduler = heartbeatScheduler;
        if (this.allowedOrigins.isEmpty() || this.allowedOrigins.contains("*")) {
            throw new IllegalStateException("Configure explicit WebSocket origins; wildcard origins are not allowed");
        }
        for (String origin : this.allowedOrigins) {
            URI uri = URI.create(origin);
            if (!List.of("http", "https").contains(uri.getScheme()) || !StringUtils.hasText(uri.getHost())
                    || uri.getRawPath() != null && !uri.getRawPath().isEmpty()) {
                throw new IllegalStateException("Invalid WebSocket origin configuration");
            }
        }
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOrigins(allowedOrigins.toArray(String[]::new));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {10_000, 10_000})
                .setTaskScheduler(heartbeatScheduler);
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void configureClientInboundChannel(org.springframework.messaging.simp.config.ChannelRegistration registration) {
        registration.taskExecutor().corePoolSize(4).maxPoolSize(8).queueCapacity(500);
    }

    @Override
    public void configureClientOutboundChannel(org.springframework.messaging.simp.config.ChannelRegistration registration) {
        registration.taskExecutor().corePoolSize(4).maxPoolSize(8).queueCapacity(500);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(64 * 1024)
                .setSendTimeLimit(5_000)
                .setSendBufferSizeLimit(256 * 1024);
    }
}
