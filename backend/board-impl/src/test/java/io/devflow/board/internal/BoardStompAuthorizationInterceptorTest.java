package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.common.security.AuthenticatedSession;
import java.time.Instant;
import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

class BoardStompAuthorizationInterceptorTest {

    private final BoardRepository boardRepository = mock(BoardRepository.class);
    private final WorkspaceMembershipPermissionService permissionService =
            mock(WorkspaceMembershipPermissionService.class);
    private final BoardSubscriptionRegistry subscriptionRegistry = new BoardSubscriptionRegistry();
    @SuppressWarnings("unchecked")
    private final ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
    private final BoardStompAuthorizationInterceptor interceptor = new BoardStompAuthorizationInterceptor(
            boardRepository, permissionService, subscriptionRegistry, meterRegistryProvider);

    @Test
    void registersOnlyAWorkspaceMemberOnAnExactCanonicalBoardTopic() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(userId, workspaceId)).thenReturn(true);

        Message<byte[]> message = subscribeMessage("session-1", "subscription-1", boardId.toString(),
                new AuthenticatedSession(userId, Instant.now().plusSeconds(60)));
        Message<?> result = interceptor.preSend(message, null);

        assertThat(result).isSameAs(message);
        assertThat(subscriptionRegistry.activeSessionCount()).isEqualTo(1);
        assertThat(subscriptionRegistry.activeSubscriptionCount()).isEqualTo(1);
        assertThat(subscriptionRegistry.find("session-1", "subscription-1").boardId()).isEqualTo(boardId);
    }

    @Test
    void rejectsAnOutsiderWithoutRegisteringTheSubscription() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(userId, workspaceId)).thenReturn(false);

        assertThatThrownBy(() -> interceptor.preSend(subscribeMessage("session-1", "sub-1", boardId.toString(),
                new AuthenticatedSession(userId, Instant.now().plusSeconds(60))), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("ACCESS_DENIED");
        assertThat(subscriptionRegistry.activeSubscriptionCount()).isZero();
    }

    @Test
    void rejectsWildcardsMalformedDestinationsAndExpiredSessions() {
        UUID userId = UUID.randomUUID();
        AuthenticatedSession valid = new AuthenticatedSession(userId, Instant.now().plusSeconds(60));
        AuthenticatedSession expired = new AuthenticatedSession(userId, Instant.now().minusSeconds(1));

        assertThatThrownBy(() -> interceptor.preSend(subscribeMessage("session-1", "sub-1", "*", valid), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("INVALID_DESTINATION");
        assertThatThrownBy(() -> interceptor.preSend(subscribeMessage("session-1", "sub-1", "../secret", valid), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("INVALID_DESTINATION");
        assertThatThrownBy(() -> interceptor.preSend(subscribeMessage("session-1", "sub-1",
                UUID.randomUUID().toString(), expired), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("AUTH_REQUIRED");
        assertThat(subscriptionRegistry.activeSubscriptionCount()).isZero();
    }

    /**
     * T-050: inbound frames run on several channel threads, so a quick resubscribe (UNSUBSCRIBE sub-0, SUBSCRIBE
     * sub-1) can be handled in either order. Subscriptions are keyed by session and subscription id, so the late
     * UNSUBSCRIBE of the old id cannot remove the new subscription.
     */
    @Test
    void aLateUnsubscribeOfTheOldIdKeepsTheNewSubscription() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(userId, workspaceId)).thenReturn(true);
        AuthenticatedSession identity = new AuthenticatedSession(userId, Instant.now().plusSeconds(60));

        interceptor.preSend(subscribeMessage("session-1", "sub-0", boardId.toString(), identity), null);
        interceptor.preSend(subscribeMessage("session-1", "sub-1", boardId.toString(), identity), null);
        interceptor.preSend(unsubscribeMessage("session-1", "sub-0"), null);

        assertThat(subscriptionRegistry.find("session-1", "sub-0")).isNull();
        assertThat(subscriptionRegistry.find("session-1", "sub-1").boardId()).isEqualTo(boardId);
        assertThat(subscriptionRegistry.activeSubscriptionCount()).isEqualTo(1);
    }

    @Test
    void authorizesPresenceTopicForMemberTracksAfterBrokerHandleAndRejectsSendOrOutsider() {
        BoardPresenceService presenceService = mock(BoardPresenceService.class);
        BoardStompAuthorizationInterceptor presenceInterceptor = new BoardStompAuthorizationInterceptor(
                boardRepository, permissionService, subscriptionRegistry, presenceService, meterRegistryProvider);

        UUID memberId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(memberId, workspaceId)).thenReturn(true);
        when(permissionService.isMember(outsiderId, workspaceId)).thenReturn(false);

        AuthenticatedSession memberSession = new AuthenticatedSession(memberId, Instant.now().plusSeconds(60));
        AuthenticatedSession outsiderSession = new AuthenticatedSession(outsiderId, Instant.now().plusSeconds(60));

        // Outsider subscribe to /presence rejected with ACCESS_DENIED.
        assertThatThrownBy(() -> presenceInterceptor.preSend(
                subscribeMessage("s-out", "sub-1", boardId + "/presence", outsiderSession), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("ACCESS_DENIED");
        verify(presenceService, never()).registerSubscription(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        // Client SEND to /presence topic rejected with ACCESS_DENIED (fail-closed, zero spoofing).
        StompHeaderAccessor sendAccessor = StompHeaderAccessor.create(StompCommand.SEND);
        sendAccessor.setSessionId("s-mem");
        sendAccessor.setDestination("/topic/boards/" + boardId + "/presence");
        sendAccessor.setLeaveMutable(true);
        assertThatThrownBy(() -> presenceInterceptor.preSend(
                MessageBuilder.createMessage(new byte[0], sendAccessor.getMessageHeaders()), null))
                .isInstanceOf(MessageDeliveryException.class)
                .hasMessage("ACCESS_DENIED");

        // Member subscribe accepted on preSend, presence registered ONLY on afterMessageHandled for broker handler.
        Message<byte[]> subMsg = subscribeMessage("s-mem", "sub-p1", boardId + "/presence", memberSession);
        presenceInterceptor.preSend(subMsg, null);
        BoardSubscription registered = subscriptionRegistry.find("s-mem", "sub-p1");
        assertThat(registered).isNotNull();
        assertThat(registered.presence()).isTrue();
        verify(presenceService, never()).registerSubscription(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        AbstractBrokerMessageHandler brokerHandler = mock(AbstractBrokerMessageHandler.class);
        presenceInterceptor.afterMessageHandled(subMsg, null, brokerHandler, null);
        verify(presenceService).registerSubscription(
                boardId, workspaceId, memberId, "s-mem", "sub-p1", memberSession.expiresAt());

        // UNSUBSCRIBE removes presence subscription.
        presenceInterceptor.preSend(unsubscribeMessage("s-mem", "sub-p1"), null);
        verify(presenceService).unregisterSubscription("s-mem", "sub-p1");
    }

    @Test
    void afterMessageHandledCleansUpWhenSubscriptionIdIsReusedForAnotherBoardOrTopic() {
        BoardPresenceService presenceService = mock(BoardPresenceService.class);
        BoardStompAuthorizationInterceptor presenceInterceptor = new BoardStompAuthorizationInterceptor(
                boardRepository, permissionService, subscriptionRegistry, presenceService, meterRegistryProvider);

        UUID memberId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID boardB = UUID.randomUUID();
        when(boardRepository.findWorkspaceIdByBoardId(boardA)).thenReturn(Optional.of(workspaceId));
        when(boardRepository.findWorkspaceIdByBoardId(boardB)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(memberId, workspaceId)).thenReturn(true);

        AuthenticatedSession memberSession = new AuthenticatedSession(memberId, Instant.now().plusSeconds(60));
        Message<byte[]> subBoardAPresence = subscribeMessage("s-race", "sub-1", boardA + "/presence", memberSession);
        presenceInterceptor.preSend(subBoardAPresence, null);

        // Simulate concurrent UNSUBSCRIBE + SUBSCRIBE reusing sub-1 for boardB's mutation topic while register runs.
        org.mockito.Mockito.doAnswer(invocation -> {
            subscriptionRegistry.unregister("s-race", "sub-1");
            subscriptionRegistry.register("s-race", memberSession, "sub-1",
                    new BoardSubscription(boardB, workspaceId, false));
            return null;
        }).when(presenceService).registerSubscription(
                boardA, workspaceId, memberId, "s-race", "sub-1", memberSession.expiresAt());

        AbstractBrokerMessageHandler brokerHandler = mock(AbstractBrokerMessageHandler.class);
        presenceInterceptor.afterMessageHandled(subBoardAPresence, null, brokerHandler, null);

        verify(presenceService).unregisterSubscriptionIfMatches("s-race", "sub-1", boardA, memberId);
    }

    @Test
    void outboundInterceptorEvictsEntireExpiredSessionIncludingSiblingPresenceSubscription() {
        BoardPresenceService presenceService = mock(BoardPresenceService.class);
        BoardOutboundAuthorizationInterceptor outboundInterceptor = new BoardOutboundAuthorizationInterceptor(
                subscriptionRegistry, permissionService, presenceService, meterRegistryProvider);

        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        AuthenticatedSession expiredSession = new AuthenticatedSession(userId, Instant.now().minusSeconds(1));

        // Session holds both a board mutation sub and a sibling /presence sub.
        subscriptionRegistry.register("s-exp", expiredSession, "sub-mut",
                new BoardSubscription(boardId, workspaceId, false));
        subscriptionRegistry.register("s-exp", expiredSession, "sub-pres",
                new BoardSubscription(boardId, workspaceId, true));

        org.springframework.messaging.simp.SimpMessageHeaderAccessor outboundAccessor =
                org.springframework.messaging.simp.SimpMessageHeaderAccessor.create(
                        org.springframework.messaging.simp.SimpMessageType.MESSAGE);
        outboundAccessor.setSessionId("s-exp");
        outboundAccessor.setSubscriptionId("sub-mut");
        outboundAccessor.setDestination("/topic/boards/" + boardId);
        outboundAccessor.setLeaveMutable(true);

        Message<?> result = outboundInterceptor.beforeHandle(
                MessageBuilder.createMessage(new byte[0], outboundAccessor.getMessageHeaders()), null, null);

        assertThat(result).isNull();
        assertThat(subscriptionRegistry.find("s-exp", "sub-mut")).isNull();
        assertThat(subscriptionRegistry.find("s-exp", "sub-pres")).isNull();
        assertThat(subscriptionRegistry.activeSessionCount()).isZero();
        verify(presenceService).unregisterSession("s-exp");
    }

    private static Message<byte[]> unsubscribeMessage(String sessionId, String subscriptionId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.UNSUBSCRIBE);
        accessor.setSessionId(sessionId);
        accessor.setSubscriptionId(subscriptionId);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static Message<byte[]> subscribeMessage(
            String sessionId, String subscriptionId, String destination, AuthenticatedSession identity) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionId(sessionId);
        accessor.setSubscriptionId(subscriptionId);
        accessor.setDestination("/topic/boards/" + destination);
        accessor.setSessionAttributes(new HashMap<>());
        accessor.getSessionAttributes().put(AuthenticatedSession.STOMP_SESSION_ATTRIBUTE, identity);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
