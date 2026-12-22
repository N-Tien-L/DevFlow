package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.exception.WorkspacePermissionDeniedException;
import io.devflow.auth.internal.repository.WorkspaceErasureReceiptRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

class WorkspaceDeletionServiceTest {

    private final WorkspaceRepository workspaceRepository = mock(WorkspaceRepository.class);
    private final WorkspaceMemberRepository memberRepository = mock(WorkspaceMemberRepository.class);
    private final WorkspaceInvitationRepository invitationRepository = mock(WorkspaceInvitationRepository.class);
    private final WorkspaceSecurityAuditEventRepository auditRepository =
            mock(WorkspaceSecurityAuditEventRepository.class);
    private final WorkspaceErasureReceiptRepository receiptRepository =
            mock(WorkspaceErasureReceiptRepository.class);
    private final WorkspaceLifecycleLock lifecycleLock = mock(WorkspaceLifecycleLock.class);
    private final RateLimiterService rateLimiterService = mock(RateLimiterService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-18T10:00:00.123456Z"), ZoneOffset.UTC);

    private final WorkspaceDeletionService service = new WorkspaceDeletionService(
            workspaceRepository, memberRepository, invitationRepository, auditRepository,
            receiptRepository, lifecycleLock, rateLimiterService, eventPublisher, clock);

    @Test
    void deleteUsesExactLockOrderThenAcknowledgedErasureThenExplicitAuthCleanup() {
        UUID actorId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UserEntity owner = mock(UserEntity.class);
        when(owner.getId()).thenReturn(actorId);
        WorkspaceEntity workspace = mock(WorkspaceEntity.class);
        when(workspace.getOwner()).thenReturn(owner);
        when(workspace.getName()).thenReturn("Exact Name");
        WorkspaceMemberEntity membership = mock(WorkspaceMemberEntity.class);
        when(membership.getRole()).thenReturn(WorkspaceRole.OWNER);
        when(workspaceRepository.findByIdForUpdate(workspaceId)).thenReturn(Optional.of(workspace));
        when(memberRepository.findByWorkspaceIdAndUserIdForUpdate(workspaceId, actorId))
                .thenReturn(Optional.of(membership));
        doAnswer(invocation -> {
            Object event = invocation.getArgument(0);
            if (event instanceof WorkspaceErasureRequestedEvent erasure) {
                for (Participant participant : Participant.values()) {
                    erasure.acknowledge(participant);
                }
            }
            return null;
        }).when(eventPublisher).publishEvent(any(Object.class));

        service.deleteWorkspace(actorId, workspaceId, "Exact Name");

        InOrder order = inOrder(lifecycleLock, workspaceRepository, memberRepository, eventPublisher,
                auditRepository, invitationRepository, receiptRepository);
        order.verify(lifecycleLock).lockExclusive(workspaceId);
        order.verify(workspaceRepository).findByIdForUpdate(workspaceId);
        order.verify(memberRepository).findByWorkspaceIdAndUserIdForUpdate(workspaceId, actorId);
        order.verify(eventPublisher).publishEvent(any(WorkspaceErasureRequestedEvent.class));
        order.verify(auditRepository).deleteByWorkspaceId(workspaceId);
        order.verify(memberRepository).deleteByWorkspaceId(workspaceId);
        order.verify(invitationRepository).deleteByWorkspaceId(workspaceId);
        order.verify(workspaceRepository).deleteAllByIdIn(java.util.List.of(workspaceId));
        order.verify(receiptRepository).saveAndFlush(any());
        verify(eventPublisher, never()).publishEvent(any(io.devflow.common.event.WorkspaceDeletedEvent.class));
    }

    @Test
    void deleteRejectsAdminBeforePublishingErasure() {
        UUID actorId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UserEntity owner = mock(UserEntity.class);
        when(owner.getId()).thenReturn(ownerId);
        WorkspaceEntity workspace = mock(WorkspaceEntity.class);
        when(workspace.getOwner()).thenReturn(owner);
        WorkspaceMemberEntity membership = mock(WorkspaceMemberEntity.class);
        when(membership.getRole()).thenReturn(WorkspaceRole.ADMIN);
        when(workspaceRepository.findByIdForUpdate(workspaceId)).thenReturn(Optional.of(workspace));
        when(memberRepository.findByWorkspaceIdAndUserIdForUpdate(workspaceId, actorId))
                .thenReturn(Optional.of(membership));

        assertThatThrownBy(() -> service.deleteWorkspace(actorId, workspaceId, "Any"))
                .isInstanceOf(WorkspacePermissionDeniedException.class);
        verify(eventPublisher, never()).publishEvent(any(Object.class));
        verify(auditRepository, never()).deleteByWorkspaceId(any());
    }
}
