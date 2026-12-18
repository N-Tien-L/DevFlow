package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Unit tests for {@link BoardWorkspaceWriteFence}, lock-order enforcement in
 * {@link WorkspaceMembershipPermissionService}, {@link GitTaskTransitionService} write fencing,
 * and {@link BoardPresenceService} erasure eviction (T-064 tasks 3.2 &amp; 3.3).
 */
class BoardWorkspaceWriteFenceTest {

    @Test
    void writeFenceGrantsDeniesAndFailsClosedOnMissingDuplicateOrThrowingListener() {
        UUID wsId = UUID.randomUUID();

        ApplicationEventPublisher granted = event -> ((WorkspaceWriteAccessRequestedEvent) event).recordDecision(true);
        assertThat(new BoardWorkspaceWriteFence(granted).isAllowed(wsId)).isTrue();

        ApplicationEventPublisher denied = event -> ((WorkspaceWriteAccessRequestedEvent) event).recordDecision(false);
        assertThat(new BoardWorkspaceWriteFence(denied).isAllowed(wsId)).isFalse();

        ApplicationEventPublisher noListener = event -> {};
        assertThatThrownBy(() -> new BoardWorkspaceWriteFence(noListener).isAllowed(wsId))
                .isInstanceOf(BoardApiException.class)
                .hasMessageContaining("could not be verified");

        ApplicationEventPublisher duplicate = event -> {
            WorkspaceWriteAccessRequestedEvent e = (WorkspaceWriteAccessRequestedEvent) event;
            e.recordDecision(true);
            e.recordDecision(true);
        };
        assertThatThrownBy(() -> new BoardWorkspaceWriteFence(duplicate).isAllowed(wsId))
                .isInstanceOf(BoardApiException.class);

        ApplicationEventPublisher throwing = event -> {
            throw new IllegalStateException("lock timeout");
        };
        assertThatThrownBy(() -> new BoardWorkspaceWriteFence(throwing).isAllowed(wsId))
                .isInstanceOf(BoardApiException.class);
    }

    @Test
    void membershipServiceAcquiresWriteFenceBeforeUserWriteLockAndShortCircuitsWhenDenied() {
        UUID userId = UUID.randomUUID();
        UUID wsId = UUID.randomUUID();

        BoardWorkspaceWriteFence fence = mock(BoardWorkspaceWriteFence.class);
        UserWriteLock userWriteLock = mock(UserWriteLock.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        when(fence.isAllowed(wsId)).thenReturn(true);
        doAnswer(inv -> {
            ((WorkspaceMembershipCheckRequestedEvent) inv.getArgument(0)).recordDecision(true);
            return null;
        }).when(publisher).publishEvent(any(WorkspaceMembershipCheckRequestedEvent.class));

        WorkspaceMembershipPermissionService service =
                new WorkspaceMembershipPermissionService(publisher, userWriteLock, fence);
        assertThat(service.isMember(userId, wsId)).isTrue();

        InOrder order = inOrder(fence, userWriteLock, publisher);
        order.verify(fence).isAllowed(wsId);
        order.verify(userWriteLock).lockShared(userId);
        order.verify(publisher).publishEvent(any(WorkspaceMembershipCheckRequestedEvent.class));

        // When write fence denies, UserWriteLock and membership check are never touched.
        BoardWorkspaceWriteFence denyingFence = mock(BoardWorkspaceWriteFence.class);
        UserWriteLock untouchedLock = mock(UserWriteLock.class);
        ApplicationEventPublisher untouchedPublisher = mock(ApplicationEventPublisher.class);
        when(denyingFence.isAllowed(wsId)).thenReturn(false);

        WorkspaceMembershipPermissionService deniedService =
                new WorkspaceMembershipPermissionService(untouchedPublisher, untouchedLock, denyingFence);
        assertThat(deniedService.isMember(userId, wsId)).isFalse();
        verify(untouchedLock, never()).lockShared(any());
        verify(untouchedPublisher, never()).publishEvent(any());
    }

    @Test
    void gitTaskTransitionReturnsMissingWithoutLockingBoardWhenWriteFenceDenies() {
        UUID wsId = UUID.randomUUID();
        BoardRepository boards = mock(BoardRepository.class);
        TaskRepository tasks = mock(TaskRepository.class);
        ColumnRepository columns = mock(ColumnRepository.class);
        TaskMoveExecutor moves = mock(TaskMoveExecutor.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        BoardWorkspaceWriteFence fence = mock(BoardWorkspaceWriteFence.class);
        when(fence.isAllowed(wsId)).thenReturn(false);

        GitTaskTransitionService service = new GitTaskTransitionService(
                boards, tasks, columns, moves, jdbc, new ObjectMapper(), new SimpleMeterRegistry(), true, fence);

        GitTaskTransition transition = new GitTaskTransition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                wsId,
                UUID.randomUUID(),
                "git.pr_merged",
                Instant.parse("2026-12-10T10:00:00Z"),
                "org/repo",
                "pr#42",
                "Fix bug",
                UUID.randomUUID());

        assertThat(service.apply(transition)).isEqualTo("MISSING");
        verify(fence).isAllowed(wsId);
        verify(boards, never()).findByIdForUpdate(any());
        verify(tasks, never()).findBoardIdByTaskId(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void presenceServiceEvictsWorkspaceOnErasureRequestedAfterCommit() {
        org.springframework.beans.factory.ObjectProvider<org.springframework.messaging.simp.SimpMessagingTemplate>
                templateProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
                meterProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        org.springframework.beans.factory.ObjectProvider<java.time.Clock>
                clockProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        java.time.Clock fixedClock = java.time.Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), java.time.ZoneOffset.UTC);
        when(clockProvider.getIfAvailable(any())).thenReturn(fixedClock);

        BoardPresenceService presence = new BoardPresenceService(
                mock(BoardRepository.class),
                mock(WorkspaceMembershipPermissionService.class),
                mock(AuthenticatedActorProvider.class),
                new BoardAnalyticsRateLimiter(120, 60),
                new BoardSubscriptionRegistry(),
                templateProvider,
                meterProvider,
                clockProvider);

        UUID wsErased = UUID.randomUUID();
        UUID wsKept = UUID.randomUUID();
        UUID boardErased = UUID.randomUUID();
        UUID boardKept = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant expiresAt = fixedClock.instant().plusSeconds(600);

        presence.registerSubscription(boardErased, wsErased, userId, "sess-1", "sub-1", expiresAt);
        presence.registerSubscription(boardKept, wsKept, userId, "sess-2", "sub-2", expiresAt);

        presence.onWorkspaceErasureRequested(new WorkspaceErasureRequestedEvent(wsErased, fixedClock.instant()));

        assertThat(presence.snapshotUserIds(boardErased)).isEmpty();
        assertThat(presence.snapshotUserIds(boardKept)).containsExactly(userId);
    }
}
