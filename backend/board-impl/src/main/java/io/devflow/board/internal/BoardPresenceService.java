package io.devflow.board.internal;

import io.devflow.board.api.BoardPresenceResponse;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/**
 * Lock-free in-memory tracker for realtime STOMP board presence (T-077).
 *
 * <p>All presence identities come strictly from server-verified STOMP subscriptions (never client payloads).
 * Multi-tab sessions for the same user are deduplicated per board, and no blocking I/O runs inside any map
 * compute lambda or monitor (T-050 virtual-thread safe).
 */
@Service
public class BoardPresenceService {

    private static final Logger log = LoggerFactory.getLogger(BoardPresenceService.class);

    private final BoardRepository boardRepository;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthenticatedActorProvider actorProvider;
    private final BoardAnalyticsRateLimiter rateLimiter;
    private final BoardSubscriptionRegistry subscriptionRegistry;
    private final ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final Clock clock;

    /** boardId -> (userId -> active (sessionId, subscriptionId) keys). */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<UUID, Set<SubscriptionKey>>> boardUserSessions =
            new ConcurrentHashMap<>();

    /** sessionId -> (subscriptionId -> presence registration). */
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, PresenceRegistration>> sessionRegistrations =
            new ConcurrentHashMap<>();

    public BoardPresenceService(
            BoardRepository boardRepository,
            WorkspaceMembershipPermissionService permissionService,
            AuthenticatedActorProvider actorProvider,
            BoardAnalyticsRateLimiter rateLimiter,
            BoardSubscriptionRegistry subscriptionRegistry,
            ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<Clock> clockProvider) {
        this.boardRepository = boardRepository;
        this.permissionService = permissionService;
        this.actorProvider = actorProvider;
        this.rateLimiter = rateLimiter;
        this.subscriptionRegistry = subscriptionRegistry;
        this.messagingTemplateProvider = messagingTemplateProvider;
        this.meterRegistryProvider = meterRegistryProvider;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    /** Records an authorized presence subscription after the broker has registered it. */
    public void registerSubscription(
            UUID boardId,
            UUID workspaceId,
            UUID userId,
            String sessionId,
            String subscriptionId,
            Instant expiresAt) {
        if (boardId == null || workspaceId == null || userId == null
                || !StringUtils.hasText(sessionId) || !StringUtils.hasText(subscriptionId)
                || expiresAt == null) {
            return;
        }
        SubscriptionKey key = new SubscriptionKey(sessionId, subscriptionId);
        PresenceRegistration registration = new PresenceRegistration(boardId, workspaceId, userId, expiresAt);

        AtomicReference<PresenceRegistration> replaced = new AtomicReference<>();
        sessionRegistrations.compute(sessionId, (sid, subs) -> {
            ConcurrentHashMap<String, PresenceRegistration> map = subs == null ? new ConcurrentHashMap<>() : subs;
            replaced.set(map.put(subscriptionId, registration));
            return map;
        });
        PresenceRegistration previous = replaced.get();
        if (previous != null && (!previous.boardId().equals(boardId) || !previous.userId().equals(userId))) {
            removeKeyAndBroadcast(previous.boardId(), previous.userId(), key, "leave");
        }

        AtomicBoolean userJoined = new AtomicBoolean(false);
        AtomicReference<List<UUID>> snapshotHolder = new AtomicReference<>();
        boardUserSessions.compute(boardId, (bid, users) -> {
            // Re-check registration inside the per-board bucket to linearize against concurrent UNSUBSCRIBE/DISCONNECT.
            ConcurrentHashMap<String, PresenceRegistration> currentSubs = sessionRegistrations.get(sessionId);
            if (currentSubs == null || currentSubs.get(subscriptionId) != registration) {
                return users;
            }
            ConcurrentHashMap<UUID, Set<SubscriptionKey>> map = users == null ? new ConcurrentHashMap<>() : users;
            Set<SubscriptionKey> keys = map.computeIfAbsent(userId, ignored -> {
                userJoined.set(true);
                return ConcurrentHashMap.newKeySet();
            });
            keys.add(key);
            snapshotHolder.set(sortedUsers(map));
            return map;
        });

        if (userJoined.get()) {
            recordEvent("join");
            broadcastSnapshot(boardId, snapshotHolder.get());
        }
    }

    /** Removes a single presence subscription (e.g. UNSUBSCRIBE) and broadcasts if the user left the board. */
    public void unregisterSubscription(String sessionId, String subscriptionId) {
        if (!StringUtils.hasText(sessionId) || !StringUtils.hasText(subscriptionId)) {
            return;
        }
        AtomicReference<PresenceRegistration> removed = new AtomicReference<>();
        sessionRegistrations.computeIfPresent(sessionId, (sid, subs) -> {
            removed.set(subs.remove(subscriptionId));
            return subs.isEmpty() ? null : subs;
        });
        PresenceRegistration registration = removed.get();
        if (registration == null) {
            return;
        }
        removeKeyAndBroadcast(registration.boardId(), registration.userId(),
                new SubscriptionKey(sessionId, subscriptionId), "leave");
    }

    /**
     * Removes a presence subscription only if it still targets {@code expectedBoardId}/{@code expectedUserId},
     * cleaning any key on {@code expectedBoardId} without disturbing a newer subscription reusing {@code subscriptionId}.
     */
    void unregisterSubscriptionIfMatches(
            String sessionId, String subscriptionId, UUID expectedBoardId, UUID expectedUserId) {
        if (!StringUtils.hasText(sessionId) || !StringUtils.hasText(subscriptionId)
                || expectedBoardId == null || expectedUserId == null) {
            return;
        }
        SubscriptionKey key = new SubscriptionKey(sessionId, subscriptionId);
        sessionRegistrations.computeIfPresent(sessionId, (sid, subs) -> {
            PresenceRegistration current = subs.get(subscriptionId);
            if (current != null
                    && expectedBoardId.equals(current.boardId())
                    && expectedUserId.equals(current.userId())) {
                subs.remove(subscriptionId, current);
            }
            return subs.isEmpty() ? null : subs;
        });
        removeKeyAndBroadcast(expectedBoardId, expectedUserId, key, "leave");
    }

    /** Removes every presence subscription belonging to a disconnected STOMP session. */
    public void unregisterSession(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            return;
        }
        ConcurrentHashMap<String, PresenceRegistration> removedSubs = sessionRegistrations.remove(sessionId);
        if (removedSubs == null || removedSubs.isEmpty()) {
            return;
        }
        for (Map.Entry<String, PresenceRegistration> entry : removedSubs.entrySet()) {
            PresenceRegistration reg = entry.getValue();
            removeKeyAndBroadcast(reg.boardId(), reg.userId(),
                    new SubscriptionKey(sessionId, entry.getKey()), "leave");
        }
    }

    @EventListener
    public void onSessionDisconnect(SessionDisconnectEvent event) {
        unregisterSession(event.getSessionId());
    }

    /** Immediately evicts a revoked or expired user from a specific board's presence and broadcasts if changed. */
    public void evictUserFromBoard(UUID boardId, UUID userId) {
        if (boardId == null || userId == null) {
            return;
        }
        subscriptionRegistry.unregisterUserFromBoard(userId, boardId);
        AtomicReference<Set<SubscriptionKey>> removedKeys = new AtomicReference<>();
        AtomicReference<List<UUID>> snapshotHolder = new AtomicReference<>();
        boardUserSessions.computeIfPresent(boardId, (bid, users) -> {
            Set<SubscriptionKey> keys = users.remove(userId);
            if (keys != null && !keys.isEmpty()) {
                removedKeys.set(Set.copyOf(keys));
                snapshotHolder.set(sortedUsers(users));
            }
            return users.isEmpty() ? null : users;
        });
        Set<SubscriptionKey> keys = removedKeys.get();
        if (keys != null) {
            for (SubscriptionKey key : keys) {
                sessionRegistrations.computeIfPresent(key.sessionId(), (sid, subs) -> {
                    PresenceRegistration current = subs.get(key.subscriptionId());
                    if (current != null
                            && boardId.equals(current.boardId())
                            && userId.equals(current.userId())) {
                        subs.remove(key.subscriptionId(), current);
                    }
                    return subs.isEmpty() ? null : subs;
                });
            }
            recordEvent("evict");
            broadcastSnapshot(boardId, snapshotHolder.get());
        }
    }

    /** Evicts a deleted user from all boards on this instance. */
    public void evictUser(UUID userId) {
        if (userId == null) {
            return;
        }
        for (UUID boardId : List.copyOf(boardUserSessions.keySet())) {
            ConcurrentHashMap<UUID, Set<SubscriptionKey>> users = boardUserSessions.get(boardId);
            if (users != null && users.containsKey(userId)) {
                evictUserFromBoard(boardId, userId);
            }
        }
    }

    /** Drops presence state for a deleted board without broadcasting to removed topics. */
    public void evictBoard(UUID boardId) {
        if (boardId == null) {
            return;
        }
        ConcurrentHashMap<UUID, Set<SubscriptionKey>> removed = boardUserSessions.remove(boardId);
        if (removed == null || removed.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, Set<SubscriptionKey>> entry : removed.entrySet()) {
            UUID userId = entry.getKey();
            for (SubscriptionKey key : entry.getValue()) {
                sessionRegistrations.computeIfPresent(key.sessionId(), (sid, subs) -> {
                    PresenceRegistration current = subs.get(key.subscriptionId());
                    if (current != null
                            && boardId.equals(current.boardId())
                            && userId.equals(current.userId())) {
                        subs.remove(key.subscriptionId(), current);
                    }
                    return subs.isEmpty() ? null : subs;
                });
            }
        }
    }

    /** Drops presence state for every board belonging to a deleted workspace. */
    public void evictWorkspace(UUID workspaceId) {
        if (workspaceId == null) {
            return;
        }
        Set<UUID> boardsToEvict = new HashSet<>();
        for (ConcurrentHashMap<String, PresenceRegistration> subs : sessionRegistrations.values()) {
            for (PresenceRegistration reg : subs.values()) {
                if (workspaceId.equals(reg.workspaceId())) {
                    boardsToEvict.add(reg.boardId());
                }
            }
        }
        for (UUID boardId : boardsToEvict) {
            evictBoard(boardId);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        if (event != null) {
            evictUser(event.userId());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWorkspaceDeleted(WorkspaceDeletedEvent event) {
        if (event != null) {
            evictWorkspace(event.workspaceId());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWorkspaceErasureRequested(WorkspaceErasureRequestedEvent event) {
        if (event != null) {
            evictWorkspace(event.workspaceId());
        }
    }

    /** Returns current authorized board presence snapshot for REST hydration on mount/reconnect. */
    public BoardPresenceResponse getBoardPresence(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        rateLimiter.check(actorId);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }

        pruneExpiredAndRevokedForBoard(boardId, workspaceId, actorId);
        List<UUID> activeUsers = snapshotUserIds(boardId);
        recordEvent("snapshot");
        return new BoardPresenceResponse(boardId, activeUsers, activeUsers.size(), clock.instant());
    }

    /** Package-private snapshot accessor for unit tests and internal diagnostics. */
    List<UUID> snapshotUserIds(UUID boardId) {
        ConcurrentHashMap<UUID, Set<SubscriptionKey>> users = boardUserSessions.get(boardId);
        if (users == null || users.isEmpty()) {
            return List.of();
        }
        return sortedUsers(users);
    }

    private void pruneExpiredAndRevokedForBoard(UUID boardId, UUID workspaceId, UUID verifiedActorId) {
        Instant now = clock.instant();
        List<PruneCandidate> staleCandidates = new ArrayList<>();
        Set<UUID> candidateUsers = new HashSet<>();

        ConcurrentHashMap<UUID, Set<SubscriptionKey>> users = boardUserSessions.get(boardId);
        if (users == null || users.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, Set<SubscriptionKey>> entry : users.entrySet()) {
            UUID userId = entry.getKey();
            candidateUsers.add(userId);
            for (SubscriptionKey key : entry.getValue()) {
                ConcurrentHashMap<String, PresenceRegistration> subs = sessionRegistrations.get(key.sessionId());
                PresenceRegistration reg = subs == null ? null : subs.get(key.subscriptionId());
                if (reg == null || !reg.boardId().equals(boardId) || !reg.userId().equals(userId)) {
                    // Orphaned key in boardUserSessions with no matching registration: prune directly without touching newer subs.
                    staleCandidates.add(new PruneCandidate(userId, key, null));
                } else if (!reg.expiresAt().isAfter(now)) {
                    staleCandidates.add(new PruneCandidate(userId, key, reg));
                }
            }
        }
        for (PruneCandidate candidate : staleCandidates) {
            SubscriptionKey key = candidate.key();
            PresenceRegistration expiredReg = candidate.expiredRegistration();
            if (expiredReg != null) {
                subscriptionRegistry.unregister(key.sessionId(), key.subscriptionId());
                sessionRegistrations.computeIfPresent(key.sessionId(), (sid, subs) -> {
                    subs.remove(key.subscriptionId(), expiredReg);
                    return subs.isEmpty() ? null : subs;
                });
            }
            removeKeyAndBroadcast(boardId, candidate.userId(), key, "leave");
        }

        // Recheck workspace membership outside any lock/transaction so removed members never linger as ghosts.
        ConcurrentHashMap<UUID, Set<SubscriptionKey>> remainingUsers = boardUserSessions.get(boardId);
        if (remainingUsers == null || remainingUsers.isEmpty()) {
            return;
        }
        for (UUID candidate : candidateUsers) {
            if (candidate.equals(verifiedActorId) || !remainingUsers.containsKey(candidate)) {
                continue;
            }
            if (!isCurrentMemberConservatively(candidate, workspaceId)) {
                evictUserFromBoard(boardId, candidate);
            }
        }
    }

    private boolean isCurrentMemberConservatively(UUID userId, UUID workspaceId) {
        try {
            return permissionService.isMember(userId, workspaceId);
        } catch (RuntimeException exception) {
            log.warn("Presence membership verification unavailable exceptionType={}",
                    exception.getClass().getSimpleName());
            return true;
        }
    }

    private void removeKeyAndBroadcast(UUID boardId, UUID userId, SubscriptionKey key, String metricAction) {
        AtomicBoolean userLeft = new AtomicBoolean(false);
        AtomicReference<List<UUID>> snapshotHolder = new AtomicReference<>();
        boardUserSessions.computeIfPresent(boardId, (bid, users) -> {
            Set<SubscriptionKey> keys = users.get(userId);
            if (keys != null && keys.remove(key) && keys.isEmpty()) {
                users.remove(userId, keys);
                userLeft.set(true);
                snapshotHolder.set(sortedUsers(users));
            }
            return users.isEmpty() ? null : users;
        });

        if (userLeft.get()) {
            recordEvent(metricAction);
            broadcastSnapshot(boardId, snapshotHolder.get());
        }
    }

    private void broadcastSnapshot(UUID boardId, List<UUID> activeUserIds) {
        SimpMessagingTemplate template = messagingTemplateProvider.getIfAvailable();
        if (template == null) {
            return;
        }
        List<UUID> safeUsers = activeUserIds == null ? List.of() : activeUserIds;
        BoardPresenceResponse payload = new BoardPresenceResponse(
                boardId, safeUsers, safeUsers.size(), clock.instant());
        try {
            template.convertAndSend(BoardTopicDestination.presenceTopic(boardId), payload);
        } catch (RuntimeException exception) {
            log.warn("Board presence broadcast failed boardId={} exceptionType={}",
                    boardId, exception.getClass().getSimpleName());
        }
    }

    private static List<UUID> sortedUsers(Map<UUID, Set<SubscriptionKey>> users) {
        return users.entrySet().stream()
                .filter(entry -> entry.getValue() != null && !entry.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private void recordEvent(String action) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.presence.events", "action", action).increment();
            }
        } catch (RuntimeException exception) {
            log.warn("Board presence metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }

    private record SubscriptionKey(String sessionId, String subscriptionId) {
    }

    private record PresenceRegistration(UUID boardId, UUID workspaceId, UUID userId, Instant expiresAt) {
    }

    private record PruneCandidate(UUID userId, SubscriptionKey key, PresenceRegistration expiredRegistration) {
    }
}
