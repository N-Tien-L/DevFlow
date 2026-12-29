package io.devflow.board.internal;

import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.common.security.AuthenticatedSession;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Validates Board mutation and presence STOMP subscriptions before they reach the in-memory broker,
 * and updates server-verified presence after the broker registers or removes presence subscriptions.
 */
@Component
public class BoardStompAuthorizationInterceptor implements ExecutorChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(BoardStompAuthorizationInterceptor.class);
    private static final int MAX_SUBSCRIPTIONS_PER_SESSION = 10;

    private final BoardRepository boardRepository;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardSubscriptionRegistry subscriptionRegistry;
    private final BoardPresenceService presenceService;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    @Autowired
    public BoardStompAuthorizationInterceptor(
            BoardRepository boardRepository,
            WorkspaceMembershipPermissionService permissionService,
            BoardSubscriptionRegistry subscriptionRegistry,
            BoardPresenceService presenceService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.boardRepository = boardRepository;
        this.permissionService = permissionService;
        this.subscriptionRegistry = subscriptionRegistry;
        this.presenceService = presenceService;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    /** Convenience constructor for isolated unit tests that do not exercise presence tracking. */
    BoardStompAuthorizationInterceptor(
            BoardRepository boardRepository,
            WorkspaceMembershipPermissionService permissionService,
            BoardSubscriptionRegistry subscriptionRegistry,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(boardRepository, permissionService, subscriptionRegistry, null, meterRegistryProvider);
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        return switch (accessor.getCommand()) {
            case SUBSCRIBE -> authorizeBoardSubscription(message, accessor);
            case UNSUBSCRIBE -> unregister(message, accessor);
            case DISCONNECT -> disconnect(message, accessor);
            case SEND -> authorizeBoardSend(message, accessor);
            default -> message;
        };
    }

    @Override
    public void afterMessageHandled(
            Message<?> message,
            MessageChannel channel,
            MessageHandler handler,
            Exception exception) {
        if (exception != null || presenceService == null || !(handler instanceof AbstractBrokerMessageHandler)) {
            return;
        }
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() != StompCommand.SUBSCRIBE) {
            return;
        }
        BoardTopicDestination parsed = BoardTopicDestination.parse(accessor.getDestination());
        if (parsed == null || !parsed.presence()) {
            return;
        }
        String sessionId = accessor.getSessionId();
        String subscriptionId = accessor.getSubscriptionId();
        if (!StringUtils.hasText(sessionId) || !StringUtils.hasText(subscriptionId)) {
            return;
        }
        BoardSubscription active = subscriptionRegistry.find(sessionId, subscriptionId);
        AuthenticatedSession identity = subscriptionRegistry.identityForSession(sessionId);
        if (active == null || !active.presence() || !active.boardId().equals(parsed.boardId())
                || identity == null || !identity.expiresAt().isAfter(Instant.now())) {
            return;
        }
        presenceService.registerSubscription(
                active.boardId(),
                active.workspaceId(),
                identity.userId(),
                sessionId,
                subscriptionId,
                identity.expiresAt());
        // Guard against concurrent UNSUBSCRIBE/DISCONNECT or same-subscriptionId reuse on another board/topic.
        if (!active.equals(subscriptionRegistry.find(sessionId, subscriptionId))) {
            presenceService.unregisterSubscriptionIfMatches(
                    sessionId, subscriptionId, active.boardId(), identity.userId());
        }
    }

    private Message<?> authorizeBoardSubscription(Message<?> message, StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (!BoardTopicDestination.isBoardTopic(destination)) {
            return message;
        }

        BoardTopicDestination parsed = BoardTopicDestination.parse(destination);
        if (parsed == null) {
            return reject(accessor, "INVALID_DESTINATION");
        }
        UUID boardId = parsed.boardId();

        String sessionId = accessor.getSessionId();
        String subscriptionId = accessor.getSubscriptionId();
        AuthenticatedSession identity = sessionIdentity(accessor);
        if (!StringUtils.hasText(sessionId) || !StringUtils.hasText(subscriptionId) || identity == null
                || !identity.expiresAt().isAfter(Instant.now())) {
            return reject(accessor, "AUTH_REQUIRED");
        }
        if (subscriptionRegistry.find(sessionId, subscriptionId) != null) {
            return reject(accessor, "INVALID_DESTINATION");
        }

        var workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId);
        if (workspaceId.isEmpty() || !isMember(identity, workspaceId.get())) {
            return reject(accessor, "ACCESS_DENIED");
        }
        if (subscriptionRegistry.countSubscriptionsForUser(identity.userId()) >= 25
                || subscriptionRegistry.countSubscriptionsForSession(sessionId) >= MAX_SUBSCRIPTIONS_PER_SESSION
                || subscriptionRegistry.activeSubscriptionCount() >= 200) {
            return reject(accessor, "RATE_LIMITED");
        }
        if (!subscriptionRegistry.register(sessionId, identity, subscriptionId,
                new BoardSubscription(boardId, workspaceId.get(), parsed.presence()))) {
            return reject(accessor, "INVALID_DESTINATION");
        }
        recordCounter("devflow.websocket.board.subscriptions", "accepted");
        return message;
    }

    private boolean isMember(AuthenticatedSession identity, UUID workspaceId) {
        try {
            return permissionService.isMember(identity.userId(), workspaceId);
        } catch (RuntimeException exception) {
            log.error("Board subscription membership check unavailable boardUser={} exceptionType={}",
                    identity.userId(), exception.getClass().getSimpleName());
            return false;
        }
    }

    private Message<?> unregister(Message<?> message, StompHeaderAccessor accessor) {
        String sessionId = accessor.getSessionId();
        String subscriptionId = accessor.getSubscriptionId();
        if (StringUtils.hasText(sessionId) && StringUtils.hasText(subscriptionId)) {
            BoardSubscription removed = subscriptionRegistry.unregisterAndReturn(sessionId, subscriptionId);
            if (removed != null && removed.presence() && presenceService != null) {
                presenceService.unregisterSubscription(sessionId, subscriptionId);
            }
        }
        return message;
    }

    private Message<?> disconnect(Message<?> message, StompHeaderAccessor accessor) {
        subscriptionRegistry.onDisconnect(accessor);
        if (presenceService != null) {
            presenceService.unregisterSession(accessor.getSessionId());
        }
        return message;
    }

    private Message<?> authorizeBoardSend(Message<?> message, StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (destination != null && (BoardTopicDestination.isBoardTopic(destination)
                || destination.startsWith("/app/boards"))) {
            return reject(accessor, "ACCESS_DENIED");
        }
        return message;
    }

    private Message<?> reject(StompHeaderAccessor accessor, String reason) {
        recordCounter("devflow.websocket.board.rejections", reason);
        log.warn("Board STOMP message rejected reason={} sessionId={}", reason, accessor.getSessionId());
        throw new MessageDeliveryException(reason);
    }

    private static AuthenticatedSession sessionIdentity(StompHeaderAccessor accessor) {
        if (accessor.getSessionAttributes() == null) {
            return null;
        }
        Object identity = accessor.getSessionAttributes().get(AuthenticatedSession.STOMP_SESSION_ATTRIBUTE);
        return identity instanceof AuthenticatedSession authenticatedSession ? authenticatedSession : null;
    }

    private void recordCounter(String metric, String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter(metric, "outcome", outcome).increment();
            }
        } catch (RuntimeException exception) {
            log.warn("Board STOMP metric failed metric={} exceptionType={}",
                    metric, exception.getClass().getSimpleName());
        }
    }
}
