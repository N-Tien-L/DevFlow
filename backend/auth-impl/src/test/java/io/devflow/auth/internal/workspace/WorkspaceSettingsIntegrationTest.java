package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.UpdateWorkspaceMemberRoleRequest;
import io.devflow.auth.internal.TestAuthApplication;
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
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = TestAuthApplication.class)
@AutoConfigureMockMvc
@DisplayName("T-064 workspace settings (H2 slice)")
class WorkspaceSettingsIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository workspaceInvitationRepository;
    @Autowired private WorkspaceSecurityAuditEventRepository securityAuditRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private RateLimiterService rateLimiterService;
    @Autowired private io.devflow.auth.internal.WorkspaceService workspaceService;

    @MockitoBean private BoardApi boardApi;

    @BeforeEach
    void cleanUp() {
        securityAuditRepository.deleteAll();
        workspaceInvitationRepository.deleteAll();
        workspaceMemberRepository.deleteAll();
        workspaceRepository.deleteAll();
        userRepository.deleteAll();
        rateLimiterService.clearAll();
        reset(boardApi);
    }

    private UserEntity saveUser(String email, String name) {
        UserEntity user = new UserEntity(email, "hash", name);
        user.activate(Instant.now());
        return userRepository.save(user);
    }

    private String token(UserEntity user) {
        return jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail());
    }

    private WorkspaceEntity saveWorkspace(String name, UserEntity owner) {
        String slug = "ws-" + SEQ.getAndIncrement() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return workspaceRepository.save(new WorkspaceEntity(name, slug, owner));
    }

    private WorkspaceMemberEntity addMember(WorkspaceEntity workspace, UserEntity user, WorkspaceRole role) {
        return workspaceMemberRepository.save(new WorkspaceMemberEntity(workspace, user, role));
    }

    private String auth(UserEntity user) {
        return "Bearer " + token(user);
    }

    @Test
    void getSettings_requiresAdminOrOwner_andNeverCallsBoardBeforeAuth() throws Exception {
        UserEntity owner = saveUser("owner@test.dev", "Owner");
        UserEntity admin = saveUser("admin@test.dev", "Admin");
        UserEntity member = saveUser("member@test.dev", "Member");
        UserEntity outsider = saveUser("outsider@test.dev", "Outsider");
        WorkspaceEntity workspace = saveWorkspace("Alpha", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, admin, WorkspaceRole.ADMIN);
        addMember(workspace, member, WorkspaceRole.MEMBER);

        mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/settings")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(workspace.getId().toString())))
                .andExpect(jsonPath("$.name", is("Alpha")))
                .andExpect(jsonPath("$.slug", is(workspace.getSlug())));

        mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/settings")
                        .header(HttpHeaders.AUTHORIZATION, auth(admin)))
                .andExpect(status().isOk());

        for (UserEntity denied : List.of(member, outsider, owner)) {
            if (denied == owner) {
                continue;
            }
            mockMvc.perform(get("/api/v1/workspaces/" + workspace.getId() + "/settings")
                            .header(HttpHeaders.AUTHORIZATION, auth(denied)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")));
        }
        mockMvc.perform(get("/api/v1/workspaces/" + UUID.randomUUID() + "/settings")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")));
        verifyNoInteractions(boardApi);
    }

    @Test
    void endpoints_requireJwt_andRejectPatOutsideMcp() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/workspaces/" + workspaceId + "/settings"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/workspaces/" + workspaceId + "/settings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer dfp_not-a-jwt"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/v1/workspaces/" + workspaceId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer dfp_not-a-jwt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void settingsWrite_rateLimitReturns429WithRetryAfter() throws Exception {
        UserEntity owner = saveUser("rl@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Rate", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String body = "{\"name\":\"Rate\"}"; // no-op, still consumes a token
        for (int i = 0; i < 20; i++) {
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code", is("RATE_LIMIT_EXCEEDED")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string(HttpHeaders.RETRY_AFTER, org.hamcrest.Matchers.notNullValue()));
    }

    @Test
    void patch_normalizesNfc_andRejectsInvisibleOrFormatOnlyNames() throws Exception {
        UserEntity owner = saveUser("nfc@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Old", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String nfd = Normalizer.normalize("Café Việt", Normalizer.Form.NFD);
        String body = objectMapper.writeValueAsString(Map.of("name", nfd));
        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is(Normalizer.normalize("Café Việt", Normalizer.Form.NFC))));
        assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getName())
                .isEqualTo("Café Việt");
        assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getSlug())
                .isEqualTo(workspace.getSlug());

        List<String> invisible = List.of("", "   ", "<b></b>", "\u200B", "\uFEFF", "a\u200Bb\uFEFFc\u0007");
        for (String bad : invisible) {
            int before = securityAuditRepository.findAll().size();
            if (bad.equals("a\u200Bb\uFEFFc\u0007")) {
                // Embedded format/control chars are stripped rather than rejected when visible text remains.
                String json = objectMapper.writeValueAsString(Map.of("name", bad));
                mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                                .header(HttpHeaders.AUTHORIZATION, auth(owner))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.name", is("abc")));
                continue;
            }
            String json = objectMapper.writeValueAsString(Map.of("name", bad));
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")))
                    .andExpect(jsonPath("$.errors.name", is(org.hamcrest.Matchers.notNullValue())));
            assertThat(securityAuditRepository.findAll().size()).isGreaterThanOrEqualTo(before);
        }
        assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getName()).isEqualTo("abc");
    }

    @Test
    void patch_rejectsUnknownFieldsAndEmptyPatch() throws Exception {
        UserEntity owner = saveUser("body@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Body", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        for (String body : List.of("{}", "{\"unknown\":1}", "{\"name\":\"x\",\"slug\":\"hacked\"}")) {
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")));
        }
        assertThat(securityAuditRepository.count()).isZero();
    }

    @Test
    void patch_validatesDefaultBoardUniformly_andReturnsEffectiveBoard() throws Exception {
        UserEntity owner = saveUser("board@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Boards", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        UUID activeBoard = UUID.randomUUID();
        UUID archivedBoard = UUID.randomUUID();
        UUID foreignBoard = UUID.randomUUID();
        UUID missingBoard = UUID.randomUUID();
        Instant now = Instant.now();
        when(boardApi.findBoard(activeBoard)).thenReturn(Optional.of(
                new BoardSummary(activeBoard, workspace.getId(), "Active", "", false, now, now)));
        when(boardApi.findBoard(archivedBoard)).thenReturn(Optional.of(
                new BoardSummary(archivedBoard, workspace.getId(), "Archived", "", true, now, now)));
        when(boardApi.findBoard(foreignBoard)).thenReturn(Optional.of(
                new BoardSummary(foreignBoard, UUID.randomUUID(), "Foreign", "", false, now, now)));
        when(boardApi.findBoard(missingBoard)).thenReturn(Optional.empty());

        String body = objectMapper.writeValueAsString(Map.of(
                "name", "Renamed", "defaultBoardId", activeBoard));
        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Renamed")))
                .andExpect(jsonPath("$.defaultBoardId", is(activeBoard.toString())));
        assertThat(securityAuditRepository.findAll())
                .singleElement()
                .extracting(WorkspaceSecurityAuditEventEntity::getChangedFields)
                .isEqualTo("defaultBoardId,name");
        WorkspaceSecurityAuditEventEntity audit = securityAuditRepository.findAll().get(0);
        assertThat(audit.getAction()).isEqualTo("WORKSPACE_SETTINGS_UPDATED");
        assertThat(audit.getWorkspaceId()).isEqualTo(workspace.getId());
        assertThat(audit.getActorId()).isEqualTo(owner.getId());
        assertThat(audit.getChangedFields()).doesNotContain(owner.getEmail(), "Renamed", activeBoard.toString());

        reset(boardApi);
        when(boardApi.findBoard(archivedBoard)).thenReturn(Optional.of(
                new BoardSummary(archivedBoard, workspace.getId(), "Archived", "", true, now, now)));
        when(boardApi.findBoard(foreignBoard)).thenReturn(Optional.of(
                new BoardSummary(foreignBoard, UUID.randomUUID(), "Foreign", "", false, now, now)));
        when(boardApi.findBoard(missingBoard)).thenReturn(Optional.empty());
        for (UUID invalid : List.of(archivedBoard, foreignBoard, missingBoard)) {
            String json = objectMapper.writeValueAsString(Map.of(
                    "name", "ShouldNotSave", "defaultBoardId", invalid));
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("VALIDATION_FAILED")))
                    .andExpect(jsonPath("$.errors.defaultBoardId", is(
                            "Select an active board that belongs to this workspace.")));
        }
        WorkspaceEntity reloaded = workspaceRepository.findById(workspace.getId()).orElseThrow();
        assertThat(reloaded.getName()).isEqualTo("Renamed");
        assertThat(reloaded.getDefaultBoardId()).isEqualTo(activeBoard);
        assertThat(securityAuditRepository.count()).isEqualTo(1);
    }

    @Test
    void patch_omittingStaleDefaultAllowsRename_andExplicitNullClears() throws Exception {
        UserEntity owner = saveUser("stale@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Stale", owner);
        UUID staleBoard = UUID.randomUUID();
        workspace.setDefaultBoardId(staleBoard);
        workspaceRepository.save(workspace);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        when(boardApi.findBoard(staleBoard)).thenReturn(Optional.of(
                new BoardSummary(staleBoard, workspace.getId(), "Old", "", true, Instant.now(), Instant.now())));

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Renamed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Renamed")))
                .andExpect(jsonPath("$.defaultBoardId", is(org.hamcrest.Matchers.nullValue())));
        WorkspaceEntity reloaded = workspaceRepository.findById(workspace.getId()).orElseThrow();
        assertThat(reloaded.getDefaultBoardId()).isEqualTo(staleBoard);

        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"defaultBoardId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultBoardId", is(org.hamcrest.Matchers.nullValue())));
        WorkspaceEntity cleared = workspaceRepository.findById(workspace.getId()).orElseThrow();
        assertThat(cleared.getDefaultBoardId()).isNull();
        assertThat(securityAuditRepository.findAll())
                .extracting(WorkspaceSecurityAuditEventEntity::getChangedFields)
                .containsExactlyInAnyOrder("name", "defaultBoardId");
    }

    @Test
    void patch_noOpEmitsNoAudit_andRejectedWriteRollsBackWhenAuditFails() throws Exception {
        UserEntity owner = saveUser("noop@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Same", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Same\"}"))
                .andExpect(status().isOk());
        assertThat(securityAuditRepository.count()).isZero();

        jdbc.execute("ALTER TABLE workspace_security_audit_events ADD CONSTRAINT ck_test_fail_audit "
                + "CHECK (action <> 'WORKSPACE_SETTINGS_UPDATED')");
        try {
            mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                            .header(HttpHeaders.AUTHORIZATION, auth(owner))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"MustRollback\"}"))
                    .andExpect(status().isInternalServerError());
        } finally {
            jdbc.execute("ALTER TABLE workspace_security_audit_events DROP CONSTRAINT ck_test_fail_audit");
        }
        assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getName()).isEqualTo("Same");
        assertThat(securityAuditRepository.count()).isZero();
    }

    @Test
    void patch_forbiddenMemberGets403BeforeBoardLookup() throws Exception {
        UserEntity owner = saveUser("o2@test.dev", "Owner");
        UserEntity member = saveUser("m2@test.dev", "Member");
        WorkspaceEntity workspace = saveWorkspace("Denied", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, member, WorkspaceRole.MEMBER);
        UUID candidate = UUID.randomUUID();
        mockMvc.perform(patch("/api/v1/workspaces/" + workspace.getId())
                        .header(HttpHeaders.AUTHORIZATION, auth(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Hack", "defaultBoardId", candidate))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")));
        verify(boardApi, never()).findBoard(any());
        assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getName()).isEqualTo("Denied");
    }

    @Test
    void patch_workspaceSummaryIncludesStoredDefaultBoardHint() throws Exception {
        UserEntity owner = saveUser("hint@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Hint", owner);
        UUID boardId = UUID.randomUUID();
        workspace.setDefaultBoardId(boardId);
        workspaceRepository.save(workspace);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        mockMvc.perform(get("/api/v1/auth/workspaces")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].defaultBoardId", is(boardId.toString())));
    }

    @Test
    void memberRoleChangeAndRemovalWriteAuditRows() {
        UserEntity owner = saveUser("audit-o@test.dev", "Owner");
        UserEntity member = saveUser("audit-m@test.dev", "Member");
        WorkspaceEntity workspace = saveWorkspace("Audit", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, member, WorkspaceRole.MEMBER);
        workspaceService.updateMemberRole(owner.getId(), workspace.getId(), member.getId(),
                new UpdateWorkspaceMemberRoleRequest("ADMIN"));
        workspaceService.updateMemberRole(owner.getId(), workspace.getId(), member.getId(),
                new UpdateWorkspaceMemberRoleRequest("ADMIN")); // no-op
        assertThat(securityAuditRepository.findAll())
                .extracting(WorkspaceSecurityAuditEventEntity::getAction)
                .containsExactly("WORKSPACE_MEMBER_ROLE_CHANGED");
        assertThat(workspaceMemberRepository.findByWorkspaceIdAndUserId(workspace.getId(), member.getId())
                .orElseThrow().getRole()).isEqualTo(WorkspaceRole.ADMIN);
        workspaceService.removeMember(owner.getId(), workspace.getId(), member.getId());
        assertThat(securityAuditRepository.findAll())
                .extracting(WorkspaceSecurityAuditEventEntity::getAction)
                .containsExactlyInAnyOrder("WORKSPACE_MEMBER_ROLE_CHANGED", "WORKSPACE_MEMBER_REMOVED");
    }
}
