package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.board.api.BoardPresenceResponse;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.common.security.AuthenticatedSession;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class BoardPresenceServiceUnitTest {

    private final BoardRepository boardRepository = mock(BoardRepository.class);
    private final WorkspaceMembershipPermissionService permissionService =
            mock(WorkspaceMembershipPermissionService.class);
    private final AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
    private final BoardAnalyticsRateLimiter rateLimiter = new BoardAnalyticsRateLimiter(120, 60);
    private final BoardSubscriptionRegistry subscriptionRegistry = new BoardSubscriptionRegistry();
    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private BoardPresenceService newService() {
        ObjectProvider<SimpMessagingTemplate> templateProvider = mock(ObjectProvider.class);
        when(templateProvider.getIfAvailable()).thenReturn(messagingTemplate);
        ObjectProvider<MeterRegistry> meterProvider = mock(ObjectProvider.class);
        when(meterProvider.getIfAvailable()).thenReturn(meterRegistry);
        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(clock);
        return new BoardPresenceService(
                boardRepository,
                permissionService,
                actorProvider,
                rateLimiter,
                subscriptionRegistry,
                templateProvider,
                meterProvider,
                clockProvider);
    }

    @Test
    void deduplicatesMultipleTabsPerUserAndBroadcastsOnlyWhenActiveUserSetChanges() {
        BoardPresenceService service = newService();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        Instant expiresAt = clock.instant().plusSeconds(600);

        service.registerSubscription(boardId, workspaceId, userA, "tab-a1", "sub-1", expiresAt);
        service.registerSubscription(boardId, workspaceId, userA, "tab-a2", "sub-1", expiresAt);
        assertThat(service.snapshotUserIds(boardId)).containsExactly(userA);
        verify(messagingTemplate, times(1)).convertAndSend(
                eq("/topic/boards/" + boardId + "/presence"), any(BoardPresenceResponse.class));

        service.registerSubscription(boardId, workspaceId, userB, "tab-b1", "sub-1", expiresAt);
        assertThat(service.snapshotUserIds(boardId)).containsExactlyInAnyOrder(userA, userB);
        verify(messagingTemplate, times(2)).convertAndSend(
                eq("/topic/boards/" + boardId + "/presence"), any(BoardPresenceResponse.class));

        // Closing one of userA's two tabs keeps userA present without emitting a leave broadcast.
        service.unregisterSession("tab-a1");
        assertThat(service.snapshotUserIds(boardId)).containsExactlyInAnyOrder(userA, userB);
        verify(messagingTemplate, times(2)).convertAndSend(
                eq("/topic/boards/" + boardId + "/presence"), any(BoardPresenceResponse.class));

        // Closing userA's last tab removes userA and emits a leave broadcast.
        service.unregisterSubscription("tab-a2", "sub-1");
        assertThat(service.snapshotUserIds(boardId)).containsExactly(userB);

        ArgumentCaptor<BoardPresenceResponse> captor = ArgumentCaptor.forClass(BoardPresenceResponse.class);
        verify(messagingTemplate, times(3)).convertAndSend(
                eq("/topic/boards/" + boardId + "/presence"), captor.capture());
        assertThat(captor.getAllValues().get(2).activeUserIds()).containsExactly(userB);
        assertThat(captor.getAllValues().get(2).memberCount()).isEqualTo(1);
    }

    @Test
    void getBoardPresencePrunesExpiredAndRevokedMembers() {
        BoardPresenceService service = newService();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID caller = UUID.randomUUID();
        UUID revoked = UUID.randomUUID();
        UUID expired = UUID.randomUUID();

        when(actorProvider.requireUserId()).thenReturn(caller);
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(caller, workspaceId)).thenReturn(true);
        when(permissionService.isMember(revoked, workspaceId)).thenReturn(false);

        Instant future = clock.instant().plusSeconds(300);
        Instant past = clock.instant().minusSeconds(5);
        subscriptionRegistry.register("s-revoked", new AuthenticatedSession(revoked, future),
                "sub-r", new BoardSubscription(boardId, workspaceId, true));
        service.registerSubscription(boardId, workspaceId, caller, "s-caller", "sub-c", future);
        service.registerSubscription(boardId, workspaceId, revoked, "s-revoked", "sub-r", future);
        service.registerSubscription(boardId, workspaceId, expired, "s-expired", "sub-e", past);

        BoardPresenceResponse response = service.getBoardPresence(boardId);
        assertThat(response.boardId()).isEqualTo(boardId);
        assertThat(response.activeUserIds()).containsExactly(caller);
        assertThat(response.memberCount()).isEqualTo(1);
        assertThat(subscriptionRegistry.find("s-revoked", "sub-r")).isNull();
    }

    @Test
    void prunesOrphanedBoardUserSessionEntryMissingFromSessionRegistrations() throws Exception {
        BoardPresenceService service = newService();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID caller = UUID.randomUUID();
        UUID orphanUser = UUID.randomUUID();

        when(actorProvider.requireUserId()).thenReturn(caller);
        when(boardRepository.findWorkspaceIdByBoardId(boardId)).thenReturn(Optional.of(workspaceId));
        when(permissionService.isMember(caller, workspaceId)).thenReturn(true);
        when(permissionService.isMember(orphanUser, workspaceId)).thenReturn(true);

        Instant future = clock.instant().plusSeconds(300);
        service.registerSubscription(boardId, workspaceId, caller, "s-caller", "sub-c", future);
        service.registerSubscription(boardId, workspaceId, orphanUser, "s-orphan", "sub-o", future);
        org.mockito.Mockito.clearInvocations(messagingTemplate);

        // Simulate a corrupted/orphaned sessionRegistrations entry so only boardUserSessions retains the key.
        var field = BoardPresenceService.class.getDeclaredField("sessionRegistrations");
        field.setAccessible(true);
        ((java.util.Map<?, ?>) field.get(service)).remove("s-orphan");

        BoardPresenceResponse response = service.getBoardPresence(boardId);
        assertThat(response.activeUserIds()).containsExactly(caller);
        assertThat(service.snapshotUserIds(boardId)).containsExactly(caller);
        verify(messagingTemplate, times(1)).convertAndSend(
                eq("/topic/boards/" + boardId + "/presence"), any(BoardPresenceResponse.class));
    }

    @Test
    void reusingSameSubscriptionIdOnAnotherBoardEvictsPriorBoardAndConditionalUnregisterKeepsNewBoard() {
        BoardPresenceService service = newService();
        UUID boardA = UUID.randomUUID();
        UUID boardB = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant future = clock.instant().plusSeconds(300);

        service.registerSubscription(boardA, workspaceId, userId, "s-1", "sub-1", future);
        assertThat(service.snapshotUserIds(boardA)).containsExactly(userId);

        // Reusing sub-1 on boardB evicts userId from boardA and broadcasts leave on boardA + join on boardB.
        service.registerSubscription(boardB, workspaceId, userId, "s-1", "sub-1", future);
        assertThat(service.snapshotUserIds(boardA)).isEmpty();
        assertThat(service.snapshotUserIds(boardB)).containsExactly(userId);
        verify(messagingTemplate, times(2)).convertAndSend(
                eq("/topic/boards/" + boardA + "/presence"), any(BoardPresenceResponse.class));
        verify(messagingTemplate, times(1)).convertAndSend(
                eq("/topic/boards/" + boardB + "/presence"), any(BoardPresenceResponse.class));

        // Conditional cleanup for stale boardA does NOT clobber the active registration on boardB.
        service.unregisterSubscriptionIfMatches("s-1", "sub-1", boardA, userId);
        assertThat(service.snapshotUserIds(boardB)).containsExactly(userId);

        // Conditional cleanup for matching boardB removes it cleanly.
        service.unregisterSubscriptionIfMatches("s-1", "sub-1", boardB, userId);
        assertThat(service.snapshotUserIds(boardB)).isEmpty();
    }

    @Test
    void evictBoardDropsStateWithoutBroadcasting() {
        BoardPresenceService service = newService();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        Instant future = clock.instant().plusSeconds(300);

        service.registerSubscription(boardId, workspaceId, userA, "s-1", "sub-1", future);
        org.mockito.Mockito.clearInvocations(messagingTemplate);

        service.evictBoard(boardId);
        assertThat(service.snapshotUserIds(boardId)).isEmpty();
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void evictUserFromBoardAndEvictBoardDoNotRemoveReusedSubscriptionOnAnotherBoard() throws Exception {
        BoardPresenceService service = newService();
        UUID boardA = UUID.randomUUID();
        UUID boardB = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant future = clock.instant().plusSeconds(300);

        service.registerSubscription(boardA, workspaceId, userId, "s-1", "sub-1", future);

        // Simulate a concurrent re-subscription reusing sub-1 on boardB while boardA still holds the stale key.
        var sessionRegsField = BoardPresenceService.class.getDeclaredField("sessionRegistrations");
        sessionRegsField.setAccessible(true);
        var boardSessionsField = BoardPresenceService.class.getDeclaredField("boardUserSessions");
        boardSessionsField.setAccessible(true);

        service.registerSubscription(boardB, workspaceId, userId, "s-1", "sub-1", future);
        // Re-inject a stale boardA entry referencing ("s-1", "sub-1") to simulate a concurrent eviction race.
        var boardSessions = (java.util.concurrent.ConcurrentHashMap<UUID, java.util.concurrent.ConcurrentHashMap<UUID, java.util.Set<Object>>>)
                boardSessionsField.get(service);
        var boardBKeys = boardSessions.get(boardB).get(userId);
        var staleUsersA = new java.util.concurrent.ConcurrentHashMap<UUID, java.util.Set<Object>>();
        staleUsersA.put(userId, new java.util.HashSet<>(boardBKeys));
        boardSessions.put(boardA, staleUsersA);

        service.evictUserFromBoard(boardA, userId);
        // Registration for boardB under ("s-1", "sub-1") must remain intact so later unregister cleans boardB properly.
        var sessionRegs = (java.util.Map<String, ?>) sessionRegsField.get(service);
        assertThat(sessionRegs).containsKey("s-1");
        assertThat(service.snapshotUserIds(boardB)).containsExactly(userId);

        // Repeat the same check for evictBoard(boardA).
        var staleUsersA2 = new java.util.concurrent.ConcurrentHashMap<UUID, java.util.Set<Object>>();
        staleUsersA2.put(userId, new java.util.HashSet<>(boardBKeys));
        boardSessions.put(boardA, staleUsersA2);

        service.evictBoard(boardA);
        assertThat(sessionRegs).containsKey("s-1");
        service.unregisterSubscription("s-1", "sub-1");
        assertThat(service.snapshotUserIds(boardB)).isEmpty();
    }

    @Test
    void concurrentRegisterAndUnregisterNeverLeavesGhostPresence() throws Exception {
        BoardPresenceService service = newService();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant future = clock.instant().plusSeconds(300);
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Integer> ghosts = new ArrayList<>();
        try {
            for (int round = 0; round < 2_000; round++) {
                String sid = "session-" + round;
                Future<?> reg = pool.submit(() -> {
                    barrier.await();
                    service.registerSubscription(boardId, workspaceId, userId, sid, "sub-1", future);
                    return null;
                });
                Future<?> unreg = pool.submit(() -> {
                    barrier.await();
                    service.unregisterSubscription(sid, "sub-1");
                    return null;
                });
                reg.get(5, TimeUnit.SECONDS);
                unreg.get(5, TimeUnit.SECONDS);
                // Ensure final cleanup if unregister won before register started.
                service.unregisterSubscription(sid, "sub-1");
                if (!service.snapshotUserIds(boardId).isEmpty()) {
                    ghosts.add(round);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(ghosts).isEmpty();
    }
}
