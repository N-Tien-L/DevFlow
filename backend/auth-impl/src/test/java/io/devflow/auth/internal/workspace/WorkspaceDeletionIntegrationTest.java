package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.TestAuthApplication;
import io.devflow.auth.internal.entity.InvitationStatus;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceErasureReceiptEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceInvitationEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceErasureReceiptRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(classes = {TestAuthApplication.class, WorkspaceDeletionIntegrationTest.ParticipantConfig.class})
@AutoConfigureMockMvc
@RecordApplicationEvents
@DisplayName("T-064 confirmed workspace erasure (H2 slice)")
class WorkspaceDeletionIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    enum Mode {
        ALL,
        MISSING_NOTIFICATION,
        DUPLICATE_AI,
        THROW_BOARD
    }

    static class TestErasureParticipants {
        static volatile Mode mode = Mode.ALL;

        @EventListener
        @Transactional(propagation = Propagation.MANDATORY)
        public void on(WorkspaceErasureRequestedEvent event) {
            if (mode == Mode.THROW_BOARD) {
                throw new IllegalStateException("board outbox failure");
            }
            if (mode == Mode.MISSING_NOTIFICATION) {
                event.acknowledge(Participant.BOARD);
                event.acknowledge(Participant.GITCI);
                event.acknowledge(Participant.AI);
                return;
            }
            for (Participant participant : Participant.values()) {
                event.acknowledge(participant);
            }
            if (mode == Mode.DUPLICATE_AI) {
                event.acknowledge(Participant.AI);
            }
        }
    }

    @TestConfiguration
    static class ParticipantConfig {
        @Bean
        TestErasureParticipants testErasureParticipants() {
            return new TestErasureParticipants();
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository invitationRepository;
    @Autowired private WorkspaceSecurityAuditEventRepository securityAuditRepository;
    @Autowired private WorkspaceErasureReceiptRepository receiptRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private RateLimiterService rateLimiterService;
    @Autowired private WorkspaceErasureReceiptCleanupJob cleanupJob;
    @Autowired private TestErasureParticipants participants;
    @Autowired private ApplicationEvents applicationEvents;

    @BeforeEach
    void cleanUp() {
        TestErasureParticipants.mode = Mode.ALL;
        securityAuditRepository.deleteAll();
        receiptRepository.deleteAll();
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

    private String auth(UserEntity user) {
        return "Bearer " + jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail());
    }

    private WorkspaceEntity saveWorkspace(String name, UserEntity owner) {
        String slug = "del-" + SEQ.getAndIncrement() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return workspaceRepository.save(new WorkspaceEntity(name, slug, owner));
    }

    private void addMember(WorkspaceEntity workspace, UserEntity user, WorkspaceRole role) {
        workspaceMemberRepository.save(new WorkspaceMemberEntity(workspace, user, role));
    }

    private void addAuditAndInvitation(WorkspaceEntity workspace, UserEntity owner) {
        securityAuditRepository.save(new WorkspaceSecurityAuditEventEntity(
                workspace.getId(), "WORKSPACE_SETTINGS_UPDATED", "WORKSPACE", workspace.getId(),
                "USER", owner.getId(), null, "name", Instant.now().minusSeconds(60)));
        invitationRepository.save(new WorkspaceInvitationEntity(
                workspace, "invitee@test.dev", WorkspaceRole.MEMBER,
                "hash-" + UUID.randomUUID(), owner.getId(), Instant.now().plus(Duration.ofDays(2))));
    }

    @Test
    void ownerDelete_success_removesInventoryWritesReceipt_andRequiresAllFourAcks() throws Exception {
        UserEntity owner = saveUser("del-owner@test.dev", "Owner");
        UserEntity admin = saveUser("del-admin@test.dev", "Admin");
        WorkspaceEntity workspace = saveWorkspace("Delete Me", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addAuditAndInvitation(workspace, owner);
        Instant before = Instant.now();

        mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("confirmationName", "Delete Me"))))
                .andExpect(status().isNoContent());

        assertThat(workspaceRepository.existsById(workspace.getId())).isFalse();
        assertThat(workspaceMemberRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
        assertThat(securityAuditRepository.findAll()).isEmpty();
        assertThat(receiptRepository.findAll()).singleElement().satisfies(receipt -> {
            assertThat(receipt.getAction()).isEqualTo("WORKSPACE_DELETED");
            assertThat(receipt.getErasedOnUtc()).isEqualTo(LocalDate.ofInstant(before, ZoneOffset.UTC));
            assertThat(receipt.getExpiresAt()).isAfter(before.plus(Duration.ofDays(89)));
            assertThat(receipt.getExpiresAt()).isBefore(before.plus(Duration.ofDays(91)));
        });
        assertThat(applicationEvents.stream(WorkspaceDeletedEvent.class)).isEmpty();
        List<WorkspaceErasureRequestedEvent> erasureEvents =
                applicationEvents.stream(WorkspaceErasureRequestedEvent.class).toList();
        assertThat(erasureEvents).hasSize(1);
        assertThat(erasureEvents.get(0).isComplete()).isTrue();
        assertThat(erasureEvents.get(0).acknowledgedParticipants()).containsExactlyInAnyOrder(
                Participant.values());
    }

    @Test
    void adminMemberOutsiderAndNonexistent_getSame403_andDeleteNothing() throws Exception {
        UserEntity owner = saveUser("perm-owner@test.dev", "Owner");
        UserEntity admin = saveUser("perm-admin@test.dev", "Admin");
        UserEntity member = saveUser("perm-member@test.dev", "Member");
        UserEntity outsider = saveUser("perm-outsider@test.dev", "Outsider");
        WorkspaceEntity workspace = saveWorkspace("Protected", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addMember(workspace, member, WorkspaceRole.MEMBER);
        addAuditAndInvitation(workspace, owner);
        String body = objectMapper.writeValueAsString(Map.of("confirmationName", "Protected"));

        for (var target : List.of(Map.entry(admin, workspace.getId()),
                Map.entry(member, workspace.getId()),
                Map.entry(outsider, workspace.getId()),
                Map.entry(admin, UUID.randomUUID()))) {
            mockMvc.perform(delete("/api/v1/workspaces/" + target.getValue())
                            .header(HttpHeaders.AUTHORIZATION, auth(target.getKey()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")));
        }
        assertThat(workspaceRepository.existsById(workspace.getId())).isTrue();
        assertThat(securityAuditRepository.count()).isEqualTo(1);
        assertThat(receiptRepository.count()).isZero();
        assertThat(applicationEvents.stream(WorkspaceErasureRequestedEvent.class)).isEmpty();
    }

    @Test
    void blankOrMissingConfirmation_returns400ValidationFailed() throws Exception {
        UserEntity owner = saveUser("blank@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Blank Check", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String path = "/api/v1/workspaces/" + workspace.getId();
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, auth(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")));
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmationName\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")));
        assertThat(workspaceRepository.existsById(workspace.getId())).isTrue();
    }

    @Test
    void confirmationName_exactNfcCaseSensitive_noTrim_andVietnamNfdAccepted() throws Exception {
        UserEntity owner = saveUser("nfc-delete@test.dev", "Owner");
        String nfcName = Normalizer.normalize("Công ty Việt Nam", Normalizer.Form.NFC);
        WorkspaceEntity workspace = saveWorkspace(nfcName, owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String path = "/api/v1/workspaces/" + workspace.getId();
        for (String bad : List.of("công ty việt nam", "Công ty Việt Nam ", " Công ty Việt Nam")) {
            mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("confirmationName", bad))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code", is("WORKSPACE_NAME_MISMATCH")));
        }
        assertThat(workspaceRepository.existsById(workspace.getId())).isTrue();

        String nfdName = Normalizer.normalize(nfcName, Normalizer.Form.NFD);
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("confirmationName", nfdName))))
                .andExpect(status().isNoContent());
        assertThat(workspaceRepository.existsById(workspace.getId())).isFalse();
        assertThat(receiptRepository.count()).isEqualTo(1);
    }

    @Test
    void participantFailureMissingOrDuplicateAck_returns503WithRetryAfter_andRollsBackEverything() throws Exception {
        for (Mode mode : List.of(Mode.MISSING_NOTIFICATION, Mode.DUPLICATE_AI, Mode.THROW_BOARD)) {
            cleanUp();
            TestErasureParticipants.mode = mode;
            UserEntity owner = saveUser("rollback-" + mode + "@test.dev", "Owner");
            WorkspaceEntity workspace = saveWorkspace("Rollback " + mode, owner);
            addMember(workspace, owner, WorkspaceRole.OWNER);
            addAuditAndInvitation(workspace, owner);
            mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("confirmationName", "Rollback " + mode))))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
                    .andExpect(jsonPath("$.code", is("WORKSPACE_ERASURE_UNAVAILABLE")));
            assertThat(workspaceRepository.existsById(workspace.getId())).isTrue();
            assertThat(workspaceMemberRepository.count()).isEqualTo(1);
            assertThat(invitationRepository.count()).isEqualTo(1);
            assertThat(securityAuditRepository.count()).isEqualTo(1);
            assertThat(receiptRepository.count()).isZero();
        }
    }

    @Test
    void receiptPurge_deletesOnlyExpiredInBoundedBatches() {
        Instant now = Instant.now();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        for (int i = 0; i < 3; i++) {
            receiptRepository.save(new WorkspaceErasureReceiptEntity(
                    today.minusDays(100), "WORKSPACE_DELETED", now.minusSeconds(60 + i),
                    now.minus(Duration.ofDays(100))));
        }
        receiptRepository.save(new WorkspaceErasureReceiptEntity(
                today, "WORKSPACE_DELETED", now.plus(Duration.ofDays(10)), now.minus(Duration.ofDays(80))));
        int deleted = cleanupJob.purge();
        assertThat(deleted).isEqualTo(3);
        assertThat(receiptRepository.count()).isEqualTo(1);
        assertThat(receiptRepository.findAll().get(0).getExpiresAt()).isAfter(now);
    }
}
