package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.api.DeleteAccountRequest;
import io.devflow.auth.internal.AccountDeletionService;
import io.devflow.auth.internal.TestAuthApplication;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.repository.AccountDeletionAuditRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.common.event.DeletedUser;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

@SpringBootTest(classes = TestAuthApplication.class)
class AccountDeletionAuditAnonymizationIntegrationTest {

    @Autowired private AccountDeletionService accountDeletionService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository invitationRepository;
    @Autowired private WorkspaceSecurityAuditEventRepository securityAuditRepository;
    @Autowired private AccountDeletionAuditRepository accountDeletionAuditRepository;
    @Autowired private RateLimiterService rateLimiterService;

    @BeforeEach
    void cleanUp() {
        securityAuditRepository.deleteAll();
        accountDeletionAuditRepository.deleteAll();
        invitationRepository.deleteAll();
        workspaceMemberRepository.deleteAll();
        workspaceRepository.deleteAll();
        userRepository.deleteAll();
        rateLimiterService.clearAll();
    }

    private UserEntity saveUser(String email, String rawPassword) {
        UserEntity user = new UserEntity(email, passwordEncoder.encode(rawPassword), "User");
        user.activate(Instant.now());
        return userRepository.save(user);
    }

    @Test
    void accountDeletion_deletesSoleWorkspaceAuditRows_andAnonymizesOtherWorkspaceRows() {
        String password = "SI_SECRET_PASSWORD_ABCD1234";
        UserEntity deleting = saveUser("erase@test.dev", password);
        UserEntity otherOwner = saveUser("other-owner@test.dev", password);

        WorkspaceEntity sole = workspaceRepository.save(new WorkspaceEntity("Sole", "sole-ws", deleting));
        workspaceMemberRepository.save(new WorkspaceMemberEntity(sole, deleting, WorkspaceRole.OWNER));
        WorkspaceEntity other = workspaceRepository.save(new WorkspaceEntity("Other", "other-ws", otherOwner));
        workspaceMemberRepository.save(new WorkspaceMemberEntity(other, otherOwner, WorkspaceRole.OWNER));
        workspaceMemberRepository.save(new WorkspaceMemberEntity(other, deleting, WorkspaceRole.MEMBER));

        securityAuditRepository.save(new WorkspaceSecurityAuditEventEntity(
                sole.getId(), "WORKSPACE_SETTINGS_UPDATED", "WORKSPACE", sole.getId(),
                "USER", deleting.getId(), deleting.getId(), "name", Instant.now().minusSeconds(20)));
        WorkspaceSecurityAuditEventEntity keepActor = securityAuditRepository.save(
                new WorkspaceSecurityAuditEventEntity(
                        other.getId(), "WORKSPACE_MEMBER_ROLE_CHANGED", "MEMBER", deleting.getId(),
                        "USER", deleting.getId(), deleting.getId(), "role", Instant.now().minusSeconds(10)));
        WorkspaceSecurityAuditEventEntity keepOtherActor = securityAuditRepository.save(
                new WorkspaceSecurityAuditEventEntity(
                        other.getId(), "WORKSPACE_MEMBER_REMOVED", "MEMBER", UUID.randomUUID(),
                        "USER", otherOwner.getId(), deleting.getId(), null, Instant.now().minusSeconds(5)));

        accountDeletionService.deleteAccount(deleting.getId(), new DeleteAccountRequest(password), "127.0.0.1");

        assertThat(userRepository.existsById(deleting.getId())).isFalse();
        assertThat(workspaceRepository.existsById(sole.getId())).isFalse();
        assertThat(workspaceRepository.existsById(other.getId())).isTrue();
        assertThat(securityAuditRepository.findAll())
                .filteredOn(row -> row.getWorkspaceId().equals(sole.getId()))
                .isEmpty();

        WorkspaceSecurityAuditEventEntity anonymizedActor = securityAuditRepository.findById(keepActor.getId())
                .orElseThrow();
        assertThat(anonymizedActor.getActorKind()).isEqualTo("DELETED_USER");
        assertThat(anonymizedActor.getActorId()).isEqualTo(DeletedUser.ID);
        assertThat(anonymizedActor.getSubjectId()).isEqualTo(DeletedUser.ID);

        WorkspaceSecurityAuditEventEntity subjectOnly = securityAuditRepository.findById(keepOtherActor.getId())
                .orElseThrow();
        assertThat(subjectOnly.getActorKind()).isEqualTo("USER");
        assertThat(subjectOnly.getActorId()).isEqualTo(otherOwner.getId());
        assertThat(subjectOnly.getSubjectId()).isEqualTo(DeletedUser.ID);
    }
}
