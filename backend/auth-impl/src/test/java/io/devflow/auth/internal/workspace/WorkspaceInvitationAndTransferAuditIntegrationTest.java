package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.api.AcceptInvitationRequest;
import io.devflow.auth.api.CreateInvitationRequest;
import io.devflow.auth.api.TransferWorkspaceOwnershipRequest;
import io.devflow.auth.api.WorkspaceInvitationSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.internal.TestAuthApplication;
import io.devflow.auth.internal.WorkspaceInvitationService;
import io.devflow.auth.internal.WorkspaceService;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimiterService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@SpringBootTest(classes = TestAuthApplication.class)
@RecordApplicationEvents
class WorkspaceInvitationAndTransferAuditIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository invitationRepository;
    @Autowired private WorkspaceSecurityAuditEventRepository securityAuditRepository;
    @Autowired private WorkspaceService workspaceService;
    @Autowired private WorkspaceInvitationService invitationService;
    @Autowired private RateLimiterService rateLimiterService;
    @Autowired private ApplicationEvents applicationEvents;

    @BeforeEach
    void cleanUp() {
        securityAuditRepository.deleteAll();
        invitationRepository.deleteAll();
        workspaceMemberRepository.deleteAll();
        workspaceRepository.deleteAll();
        userRepository.deleteAll();
        rateLimiterService.clearAll();
    }

    private UserEntity saveUser(String email, String name) {
        UserEntity user = new UserEntity(email, "hash", name);
        user.activate(Instant.now());
        return userRepository.save(user);
    }

    private WorkspaceEntity saveWorkspace(String name, UserEntity owner) {
        String slug = "inv-" + SEQ.getAndIncrement() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return workspaceRepository.save(new WorkspaceEntity(name, slug, owner));
    }

    private void addMember(WorkspaceEntity workspace, UserEntity user, WorkspaceRole role) {
        workspaceMemberRepository.save(new WorkspaceMemberEntity(workspace, user, role));
    }

    @Test
    void invitationCreateRevokeAccept_andOwnershipTransfer_writeAuditRowsWithoutPii() {
        UserEntity owner = saveUser("inv-owner@test.dev", "Owner");
        UserEntity invitee = saveUser("invitee@test.dev", "Invitee");
        WorkspaceEntity workspace = saveWorkspace("Invitations", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);

        WorkspaceInvitationSummary first = invitationService.invite(
                owner.getId(), workspace.getId(), new CreateInvitationRequest("invitee@test.dev", "MEMBER"));
        invitationService.revoke(owner.getId(), workspace.getId(), first.id());
        WorkspaceInvitationSummary second = invitationService.invite(
                owner.getId(), workspace.getId(), new CreateInvitationRequest("invitee@test.dev", "MEMBER"));
        String rawToken = applicationEvents.stream(InvitationEmailRequestedEvent.class)
                .reduce((a, b) -> b)
                .map(InvitationEmailRequestedEvent::rawToken)
                .orElseThrow();
        WorkspaceSummary accepted = invitationService.accept(invitee.getId(), new AcceptInvitationRequest(rawToken));
        assertThat(accepted.id()).isEqualTo(workspace.getId());
        assertThat(accepted.role()).isEqualTo("MEMBER");
        assertThat(workspaceMemberRepository.existsByWorkspaceIdAndUserId(workspace.getId(), invitee.getId())).isTrue();

        List<WorkspaceSecurityAuditEventEntity> rows = securityAuditRepository.findAll();
        assertThat(rows).extracting(WorkspaceSecurityAuditEventEntity::getAction)
                .containsExactlyInAnyOrder(
                        "WORKSPACE_INVITATION_CREATED",
                        "WORKSPACE_INVITATION_REVOKED",
                        "WORKSPACE_INVITATION_CREATED",
                        "WORKSPACE_INVITATION_ACCEPTED");
        for (WorkspaceSecurityAuditEventEntity row : rows) {
            assertThat(row.getWorkspaceId()).isEqualTo(workspace.getId());
            assertThat(row.getChangedFields()).doesNotContain("invitee@test.dev").doesNotContain(rawToken);
            assertThat(row.getResourceType()).isEqualTo("INVITATION");
        }
        assertThat(rows).filteredOn(r -> r.getAction().equals("WORKSPACE_INVITATION_REVOKED"))
                .singleElement()
                .satisfies(row -> assertThat(row.getResourceId()).isEqualTo(first.id()));
        assertThat(rows).filteredOn(r -> r.getAction().equals("WORKSPACE_INVITATION_ACCEPTED"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.getResourceId()).isEqualTo(second.id());
                    assertThat(row.getActorId()).isEqualTo(invitee.getId());
                });

        // Ownership transfer audit row.
        WorkspaceSummary transferred = workspaceService.transferOwnership(
                owner.getId(), workspace.getId(), new TransferWorkspaceOwnershipRequest(invitee.getId()));
        assertThat(transferred.role()).isEqualTo("ADMIN");
        assertThat(securityAuditRepository.findAll())
                .filteredOn(r -> r.getAction().equals("WORKSPACE_OWNERSHIP_TRANSFERRED"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.getResourceId()).isEqualTo(workspace.getId());
                    assertThat(row.getActorId()).isEqualTo(owner.getId());
                    assertThat(row.getSubjectId()).isEqualTo(invitee.getId());
                    assertThat(row.getChangedFields()).isEqualTo("ownerId,role");
                });
    }
}
