package io.devflow.board.internal;

import io.devflow.common.security.AuthenticatedSession;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.stereotype.Component;

/** Rechecks current workspace membership and token expiry immediately before WebSocket delivery. */
@Component
public class BoardOutboundAuthorizationInterceptor implements ExecutorChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(BoardOutboundAuthorizationInterceptor.class);

    private final BoardSubscriptionRegistry subscriptionRegistry;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardPresenceService presenceService;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    @Autowired
    public BoardOutboundAuthorizationInterceptor(
            BoardSubscriptionRegistry subscriptionRegistry,
            WorkspaceMembershipPermissionService permissionService,
            BoardPresenceService presenceService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.subscriptionRegistry = subscriptionRegistry;
        this.permissionService = permissionService;
        this.presenceService = presenceService;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    BoardOutboundAuthorizationInterceptor(
            BoardSubscriptionRegistry subscriptionRegistry,
            WorkspaceMembershipPermissionService permissionService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(subscriptionRegistry, permissionService, null, meterRegistryProvider);
    }

    @Override
    public Message<?> beforeHandle(
            Message<?> message,
            MessageChannel channel,
            org.springframework.messaging.MessageHandler handler) {
        var accessor = org.springframework.messaging.simp.SimpMessageHeaderAccessor.getAccessor(
                message, org.springframework.messaging.simp.SimpMessageHeaderAccessor.class);
        if (accessor == null
                || accessor.getMessageType() != SimpMessageType.MESSAGE
                || !BoardTopicDestination.isBoardTopic(accessor.getDestination())) {
            return message;
        }

        String sessionId = accessor.getSessionId();
        String subscriptionId = accessor.getSubscriptionId();
        String destination = accessor.getDestination();
        AuthenticatedSession identity = subscriptionRegistry.identityForSession(sessionId);
        BoardTopicDestination target = BoardTopicDestination.parse(destination);
        boolean canonical = target != null;
        boolean registered = identity != null
                && canonical
                && subscriptionRegistry.isAuthorized(
                        sessionId, identity, subscriptionId, target.boardId(), target.presence());
        if (!registered) {
            // If the session's JWT expired while still registered, evict stale presence so peers don't see a ghost.
            if (identity != null && canonical && !identity.expiresAt().isAfter(java.time.Instant.now())) {
                BoardSubscription expired = subscriptionRegistry.unregisterAndReturn(sessionId, subscriptionId);
                if (expired != null && expired.presence() && presenceService != null) {
                    presenceService.unregisterSubscription(sessionId, subscriptionId);
                }
            }
            record("denied");
            return null;
        }

        BoardSubscription subscription = subscriptionRegistry.find(sessionId, subscriptionId);
        if (subscription == null) {
            record("denied");
            return null;
        }
        MembershipCheck membership = checkMembership(identity, subscription.workspaceId());
        if (membership != MembershipCheck.MEMBER) {
            if (membership == MembershipCheck.NOT_MEMBER) {
                subscriptionRegistry.unregister(sessionId, subscriptionId);
                if (presenceService != null) {
                    presenceService.evictUserFromBoard(subscription.boardId(), identity.userId());
                }
            }
            record("denied");
            return null;
        }
        record("accepted");
        return message;
    }

    private MembershipCheck checkMembership(AuthenticatedSession identity, UUID workspaceId) {
        try {
            return permissionService.isMember(identity.userId(), workspaceId)
                    ? MembershipCheck.MEMBER
                    : MembershipCheck.NOT_MEMBER;
        } catch (RuntimeException exception) {
            log.error("Board realtime delivery membership check unavailable userId={} exceptionType={}",
                    identity.userId(), exception.getClass().getSimpleName());
            return MembershipCheck.UNAVAILABLE;
        }
    }

    private enum MembershipCheck {
        MEMBER,
        NOT_MEMBER,
        UNAVAILABLE
    }

    @Override
    public void afterMessageHandled(Message<?> message, MessageChannel channel,
            org.springframework.messaging.MessageHandler handler, Exception exception) {
        // SessionDisconnectEvent owns registry cleanup. A rejected delivery is intentionally
        // dropped here; it must not recursively publish an ERROR on the same outbound channel.
        if (exception instanceof TaskRejectedException) {
            record("failure");
        }
    }

    private void record(String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.realtime.deliveries", "outcome", outcome).increment();
            }
        } catch (RuntimeException exception) {
            log.warn("Board realtime delivery metric failed exceptionType={}",
                    exception.getClass().getSimpleName());
        }
    }
}
