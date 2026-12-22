package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuditActorKind;
import io.devflow.auth.api.AuditEventSource;
import io.devflow.auth.api.AuditLogItem;
import io.devflow.auth.api.AuditLogPageResponse;
import io.devflow.auth.internal.TestAuthApplication;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.exception.AuditExportBusyException;
import io.devflow.auth.internal.exception.InvalidAuditFilterException;
import io.devflow.auth.internal.exception.WorkspacePermissionDeniedException;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardAuditActorKind;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.common.event.DeletedUser;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(classes = TestAuthApplication.class)
@AutoConfigureMockMvc
@DisplayName("T-064 unified audit list and export (H2 slice)")
class WorkspaceAuditListExportIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired private WorkspaceInvitationRepository invitationRepository;
    @Autowired private WorkspaceSecurityAuditEventRepository securityAuditRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private RateLimiterService rateLimiterService;
    @Autowired private WorkspaceAuditService auditService;
    @Autowired private PlatformTransactionManager transactionManager;

    @MockitoBean private BoardApi boardApi;

    @BeforeEach
    void cleanUp() {
        securityAuditRepository.deleteAll();
        invitationRepository.deleteAll();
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

    private String auth(UserEntity user) {
        return "Bearer " + jwtTokenProvider.generateAccessToken(user.getId(), user.getEmail());
    }

    private WorkspaceEntity saveWorkspace(String name, UserEntity owner) {
        String slug = "audit-" + SEQ.getAndIncrement() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return workspaceRepository.save(new WorkspaceEntity(name, slug, owner));
    }

    private void addMember(WorkspaceEntity workspace, UserEntity user, WorkspaceRole role) {
        workspaceMemberRepository.save(new WorkspaceMemberEntity(workspace, user, role));
    }

    private void insertAuthRow(UUID id, UUID workspaceId, String action, String resourceType, UUID resourceId,
            String actorKind, UUID actorId, UUID subjectId, String changedFields, Instant createdAt) {
        jdbc.update("""
                INSERT INTO workspace_security_audit_events
                (id, workspace_id, action, resource_type, resource_id, actor_kind, actor_id, subject_id,
                 changed_fields, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, workspaceId, action, resourceType, resourceId, actorKind, actorId, subjectId,
                changedFields, Timestamp.from(createdAt));
    }

    private AuditLogPageResponse listAs(UserEntity user, String workspaceId, Map<String, String> params)
            throws Exception {
        var request = get("/api/v1/audit-logs").header(HttpHeaders.AUTHORIZATION, auth(user));
        if (workspaceId != null) {
            request = request.param("workspaceId", workspaceId);
        }
        for (var entry : params.entrySet()) {
            request = request.param(entry.getKey(), entry.getValue());
        }
        MvcResult result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(), AuditLogPageResponse.class);
    }

    @Test
    void listAndExport_denyOutsiderOrMember_beforeQueryingEitherSource() throws Exception {
        UserEntity owner = saveUser("audit-owner@test.dev", "Owner");
        UserEntity member = saveUser("audit-member@test.dev", "Member");
        UserEntity outsider = saveUser("audit-outsider@test.dev", "Outsider");
        WorkspaceEntity workspace = saveWorkspace("Scoped", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        addMember(workspace, member, WorkspaceRole.MEMBER);

        for (UserEntity denied : List.of(member, outsider)) {
            mockMvc.perform(get("/api/v1/audit-logs")
                            .header(HttpHeaders.AUTHORIZATION, auth(denied))
                            .param("workspaceId", workspace.getId().toString()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")));
            mockMvc.perform(get("/api/v1/audit-logs/export")
                            .header(HttpHeaders.AUTHORIZATION, auth(denied))
                            .param("workspaceId", workspace.getId().toString())
                            .param("format", "csv"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code", is("WORKSPACE_PERMISSION_DENIED")))
                    .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        }
        verifyNoInteractions(boardApi);
    }

    @Test
    void list_validatesStrictFiltersAndCutoffBounds() throws Exception {
        UserEntity owner = saveUser("filter@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Filters", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String ws = workspace.getId().toString();
        Instant now = Instant.now();

        List<Map<String, String>> invalid = List.of(
                Map.of("workspaceId", "not-a-uuid"),
                Map.of("workspaceId", ws, "source", "OTHER"),
                Map.of("workspaceId", ws, "actor", "bad"),
                Map.of("workspaceId", ws, "action", "BOARD_MOVE"),
                Map.of("workspaceId", ws, "action", "UNKNOWN_ACTION"),
                Map.of("workspaceId", ws, "from", "yesterday"),
                Map.of("workspaceId", ws, "to", "2026-99-99T00:00:00Z"),
                Map.of("workspaceId", ws, "cutoff", "bad"),
                Map.of("workspaceId", ws, "from", now.plusSeconds(20).toString()),
                Map.of("workspaceId", ws, "from", now.minusSeconds(10).toString(),
                        "to", now.minusSeconds(20).toString()),
                Map.of("workspaceId", ws, "from", now.minusSeconds(10).toString(),
                        "cutoff", now.minusSeconds(20).toString()),
                Map.of("workspaceId", ws, "cutoff", now.plusSeconds(10).toString()),
                Map.of("workspaceId", ws, "page", "-1"),
                Map.of("workspaceId", ws, "page", "200"),
                Map.of("workspaceId", ws, "page", "abc"));
        for (Map<String, String> params : invalid) {
            var request = get("/api/v1/audit-logs").header(HttpHeaders.AUTHORIZATION, auth(owner));
            for (var entry : params.entrySet()) {
                request = request.param(entry.getKey(), entry.getValue());
            }
            mockMvc.perform(request)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("INVALID_AUDIT_FILTER")));
        }
        mockMvc.perform(get("/api/v1/audit-logs").header(HttpHeaders.AUTHORIZATION, auth(owner)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("INVALID_AUDIT_FILTER")));

        Instant providedCutoff = now.plusSeconds(4).truncatedTo(ChronoUnit.MICROS);
        AuditLogPageResponse withinTolerance = listAs(owner, ws,
                Map.of("cutoff", providedCutoff.toString()));
        assertThat(withinTolerance.cutoff()).isEqualTo(providedCutoff);
        AuditLogPageResponse minted = listAs(owner, ws, Map.of());
        assertThat(minted.cutoff().getNano() % 1000).isZero();
        assertThat(minted.page()).isZero();
        assertThat(minted.size()).isEqualTo(50);
        assertThat(minted.hasNext()).isFalse();
        assertThat(minted.pageLimitReached()).isFalse();
        assertThat(WorkspaceAuditService.AUTH_ACTIONS).hasSize(7);
        assertThat(WorkspaceAuditService.BOARD_ACTIONS).hasSize(20)
                .contains("TASK_MOVED", "TASK_COMMENT_EDITED", "TASK_LINK_CREATED")
                .doesNotContain("BOARD_MOVE");
    }

    @Test
    void list_mergesByTimeSourceAndUnsignedUuid_andFiltersActorSourceAction() throws Exception {
        UserEntity owner = saveUser("merge@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Merge", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        UUID ws = workspace.getId();
        Instant t = Instant.parse("2026-12-15T10:00:00.123456Z");
        UUID authHigh = UUID.fromString("80000000-0000-0000-0000-000000000001");
        UUID authLow = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
        UUID authDeleted = UUID.fromString("40000000-0000-0000-0000-000000000001");
        insertAuthRow(authHigh, ws, "WORKSPACE_SETTINGS_UPDATED", "WORKSPACE", ws,
                "USER", owner.getId(), null, "name,defaultBoardId", t);
        insertAuthRow(authLow, ws, "WORKSPACE_MEMBER_ROLE_CHANGED", "MEMBER", UUID.randomUUID(),
                "USER", owner.getId(), owner.getId(), "role", t);
        insertAuthRow(authDeleted, ws, "WORKSPACE_MEMBER_REMOVED", "MEMBER", UUID.randomUUID(),
                "DELETED_USER", DeletedUser.ID, DeletedUser.ID, null, t);
        UUID boardHigh = UUID.fromString("90000000-0000-0000-0000-000000000001");
        UUID boardLow = UUID.fromString("6fffffff-ffff-ffff-ffff-ffffffffffff");
        UUID boardGit = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        UUID boardUserId = UUID.randomUUID();
        WorkspaceAuditSlice boardSlice = new WorkspaceAuditSlice(List.of(
                new BoardAuditProjectionItem(boardHigh, "TASK_MOVED", "TASK", UUID.randomUUID(),
                        BoardAuditActorKind.USER, owner.getId(), List.of("columnId", "position"), t),
                new BoardAuditProjectionItem(boardLow, "TASK_CREATED", "TASK", UUID.randomUUID(),
                        BoardAuditActorKind.USER, boardUserId, List.of("title"), t),
                new BoardAuditProjectionItem(boardGit, "TASK_MOVED", "TASK", UUID.randomUUID(),
                        BoardAuditActorKind.SYSTEM_GIT, null, List.of("columnId"), t)
        ), false);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class))).thenReturn(boardSlice);

        AuditLogPageResponse all = listAs(owner, ws.toString(), Map.of());
        assertThat(all.items()).extracting(AuditLogItem::id).containsExactly(
                "AUTH:" + authHigh,
                "AUTH:" + authLow,
                "AUTH:" + authDeleted,
                "BOARD:" + boardHigh,
                "BOARD:" + boardLow,
                "BOARD:" + boardGit);
        assertThat(all.items().get(2).actorKind()).isEqualTo(AuditActorKind.DELETED_USER);
        assertThat(all.items().get(2).actorId()).isEqualTo(DeletedUser.ID);
        assertThat(all.items().get(0).changedFields()).containsExactly("defaultBoardId", "name");
        assertThat(all.items().get(5).actorKind()).isEqualTo(AuditActorKind.SYSTEM_GIT);
        assertThat(all.items().get(5).actorId()).isNull();

        AuditLogPageResponse deletedActor = listAs(owner, ws.toString(),
                Map.of("actor", DeletedUser.ID.toString()));
        assertThat(deletedActor.items()).extracting(AuditLogItem::id).containsExactly("AUTH:" + authDeleted);

        AuditLogPageResponse ownerActor = listAs(owner, ws.toString(),
                Map.of("actor", owner.getId().toString()));
        assertThat(ownerActor.items()).extracting(AuditLogItem::id)
                .containsExactly("AUTH:" + authHigh, "AUTH:" + authLow, "BOARD:" + boardHigh);
        assertThat(ownerActor.items()).noneMatch(item -> item.actorKind() == AuditActorKind.SYSTEM_GIT);

        reset(boardApi);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class)))
                .thenReturn(WorkspaceAuditSlice.empty());
        AuditLogPageResponse authOnly = listAs(owner, ws.toString(), Map.of("source", "AUTH"));
        assertThat(authOnly.items()).allMatch(item -> item.source() == AuditEventSource.AUTH);
        assertThat(authOnly.items()).hasSize(3);
        verifyNoInteractions(boardApi);

        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class))).thenReturn(boardSlice);
        AuditLogPageResponse boardOnly = listAs(owner, ws.toString(), Map.of("source", "BOARD"));
        assertThat(boardOnly.items()).allMatch(item -> item.source() == AuditEventSource.BOARD);
        assertThat(boardOnly.items()).hasSize(3);

        reset(boardApi);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class)))
                .thenReturn(new WorkspaceAuditSlice(List.of(
                        new BoardAuditProjectionItem(boardHigh, "TASK_MOVED", "TASK", UUID.randomUUID(),
                                BoardAuditActorKind.USER, owner.getId(), List.of("columnId", "position"), t)
                ), false));
        AuditLogPageResponse taskMoved = listAs(owner, ws.toString(), Map.of("action", "TASK_MOVED"));
        assertThat(taskMoved.items()).extracting(AuditLogItem::action).containsExactly("TASK_MOVED");

        AuditLogPageResponse settingsOnly = listAs(owner, ws.toString(),
                Map.of("action", "WORKSPACE_SETTINGS_UPDATED"));
        assertThat(settingsOnly.items()).extracting(AuditLogItem::id).containsExactly("AUTH:" + authHigh);
    }

    @Test
    void list_paginatesEqualTimeEventsWithoutDuplicates() throws Exception {
        UserEntity owner = saveUser("page@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Paging", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        Instant t = Instant.parse("2026-12-15T09:00:00.000001Z");
        for (int i = 0; i < 60; i++) {
            insertAuthRow(UUID.randomUUID(), workspace.getId(), "WORKSPACE_SETTINGS_UPDATED",
                    "WORKSPACE", workspace.getId(), "USER", owner.getId(), null, "name", t);
        }
        AuditLogPageResponse page0 = listAs(owner, workspace.getId().toString(),
                Map.of("page", "0", "cutoff", t.toString()));
        AuditLogPageResponse page1 = listAs(owner, workspace.getId().toString(),
                Map.of("page", "1", "cutoff", t.toString()));
        assertThat(page0.items()).hasSize(50);
        assertThat(page0.hasNext()).isTrue();
        assertThat(page1.items()).hasSize(10);
        assertThat(page1.hasNext()).isFalse();
        Set<String> ids = new HashSet<>();
        page0.items().forEach(item -> ids.add(item.id()));
        page1.items().forEach(item -> ids.add(item.id()));
        assertThat(ids).hasSize(60);
    }

    @Test
    void page199ReportsPageLimitReached_andExportRejectsRowOverCap() throws Exception {
        UserEntity owner = saveUser("cap@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Cap", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        Instant t = Instant.parse("2026-12-15T08:00:00Z");
        List<Object[]> batch = new ArrayList<>();
        String sql = """
                INSERT INTO workspace_security_audit_events
                (id, workspace_id, action, resource_type, resource_id, actor_kind, actor_id, subject_id,
                 changed_fields, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        Timestamp ts = Timestamp.from(t);
        for (int i = 0; i < 10_001; i++) {
            batch.add(new Object[]{UUID.randomUUID(), workspace.getId(), "WORKSPACE_SETTINGS_UPDATED",
                    "WORKSPACE", workspace.getId(), "USER", owner.getId(), null, "name", ts});
        }
        jdbc.batchUpdate(sql, batch);

        AuditLogPageResponse lastPage = listAs(owner, workspace.getId().toString(),
                Map.of("page", "199", "cutoff", t.toString()));
        assertThat(lastPage.items()).hasSize(50);
        assertThat(lastPage.hasNext()).isFalse();
        assertThat(lastPage.pageLimitReached()).isTrue();
        AuditLogPageResponse previousPage = listAs(owner, workspace.getId().toString(),
                Map.of("page", "198", "cutoff", t.toString()));
        assertThat(previousPage.hasNext()).isTrue();
        assertThat(previousPage.pageLimitReached()).isFalse();

        mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", workspace.getId().toString())
                        .param("format", "csv"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("AUDIT_EXPORT_LIMIT_EXCEEDED")))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    @Test
    void export_rejectsPageAndFormat_andWritesSafeCsvRawJsonWithHeaders() throws Exception {
        UserEntity owner = saveUser("export@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Export", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        UUID ws = workspace.getId();
        Instant t = Instant.parse("2026-12-15T07:00:00.123456Z");
        UUID rowId = UUID.randomUUID();
        UUID resourceId = UUID.randomUUID();
        insertAuthRow(rowId, ws, "WORKSPACE_SETTINGS_UPDATED", "=SUM(A1)", resourceId,
                "USER", owner.getId(), null, "name,defaultBoardId", t);
        String wsStr = ws.toString();

        mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", wsStr)
                        .param("format", "csv")
                        .param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("INVALID_EXPORT_PARAMETER")))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", wsStr)
                        .param("format", "xlsx"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("INVALID_EXPORT_FORMAT")))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));

        MvcResult csvResult = mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", wsStr)
                        .param("format", "csv")
                        .param("cutoff", t.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"workspace-audit.csv\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        String csv = csvResult.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).isEqualTo(AuditCsvSanitizer.HEADER);
        assertThat(lines).hasSize(2);
        assertThat(lines[1]).contains("\"'=SUM(A1)\"");
        assertThat(lines[1]).contains("\"defaultBoardId;name\"");
        assertThat(lines[1]).contains("\"AUTH:" + rowId + "\"");

        MvcResult jsonResult = mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", wsStr)
                        .param("format", "json")
                        .param("cutoff", t.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/json; charset=UTF-8"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"workspace-audit.json\""))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        JsonNode json = objectMapper.readTree(jsonResult.getResponse().getContentAsByteArray());
        assertThat(json.isArray()).isTrue();
        assertThat(json).hasSize(1);
        assertThat(json.get(0).get("resourceType").asText()).isEqualTo("=SUM(A1)");
        assertThat(json.get(0).get("changedFields").get(0).asText()).isEqualTo("defaultBoardId");
        assertThat(json.get(0).get("changedFields").get(1).asText()).isEqualTo("name");
    }

    @Test
    void export_byteCapReturns422() throws Exception {
        UserEntity owner = saveUser("bytecap@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("ByteCap", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        String huge = "x".repeat(8 * 1024 * 1024 + 512);
        insertAuthRow(UUID.randomUUID(), workspace.getId(), "WORKSPACE_SETTINGS_UPDATED", "WORKSPACE",
                workspace.getId(), "USER", owner.getId(), null, huge, Instant.now().minusSeconds(10));
        mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, auth(owner))
                        .param("workspaceId", workspace.getId().toString())
                        .param("format", "csv"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code", is("AUDIT_EXPORT_LIMIT_EXCEEDED")))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    @Test
    void export_admissionControl_perUser429_andGlobal503() throws Exception {
        UserEntity owner = saveUser("admission-owner@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Admission", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        List<UserEntity> users = new ArrayList<>();
        users.add(owner);
        List<UserEntity> admins = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UserEntity admin = saveUser("admission-admin" + i + "@test.dev", "Admin" + i);
            addMember(workspace, admin, WorkspaceRole.ADMIN);
            admins.add(admin);
        }
        users.addAll(admins.subList(0, 3));
        UserEntity fifth = admins.get(3);
        String ws = workspace.getId().toString();

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class))).thenAnswer(inv -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return WorkspaceAuditSlice.empty();
        });
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Future<WorkspaceAuditService.ExportBuffer> first = pool.submit(
                    () -> auditService.export(owner.getId(), ws, "csv", null, null, null, null, null, null, null));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> auditService.export(
                    owner.getId(), ws, "csv", null, null, null, null, null, null, null))
                    .isInstanceOf(AuditExportBusyException.class)
                    .satisfies(ex -> {
                        AuditExportBusyException busy = (AuditExportBusyException) ex;
                        assertThat(busy.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                        assertThat(busy.getRetryAfterSeconds()).isPositive();
                    });
            release.countDown();
            first.get(5, TimeUnit.SECONDS).close();
        } finally {
            pool.shutdownNow();
        }

        reset(boardApi);
        rateLimiterService.clearAll();
        CountDownLatch enteredFour = new CountDownLatch(4);
        CountDownLatch releaseFour = new CountDownLatch(1);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class))).thenAnswer(inv -> {
            enteredFour.countDown();
            releaseFour.await(5, TimeUnit.SECONDS);
            return WorkspaceAuditSlice.empty();
        });
        ExecutorService pool2 = Executors.newFixedThreadPool(6);
        try {
            List<Future<WorkspaceAuditService.ExportBuffer>> futures = new ArrayList<>();
            for (UserEntity user : users) {
                futures.add(pool2.submit(() -> auditService.export(
                        user.getId(), ws, "csv", null, null, null, null, null, null, null)));
            }
            assertThat(enteredFour.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> auditService.export(
                    fifth.getId(), ws, "csv", null, null, null, null, null, null, null))
                    .isInstanceOf(AuditExportBusyException.class)
                    .satisfies(ex -> {
                        AuditExportBusyException busy = (AuditExportBusyException) ex;
                        assertThat(busy.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(busy.getRetryAfterSeconds()).isEqualTo(5L);
                    });
            releaseFour.countDown();
            for (Future<WorkspaceAuditService.ExportBuffer> future : futures) {
                future.get(5, TimeUnit.SECONDS).close();
            }
        } finally {
            pool2.shutdownNow();
        }
    }

    @Test
    void export_freshReadCommittedRecheckRejectsDemotedCallerAfterPrepare() {
        UserEntity owner = saveUser("demote@test.dev", "Owner");
        WorkspaceEntity workspace = saveWorkspace("Demote", owner);
        addMember(workspace, owner, WorkspaceRole.OWNER);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class))).thenAnswer(inv -> {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            tx.execute(status -> {
                WorkspaceMemberEntity membership = workspaceMemberRepository
                        .findByWorkspaceIdAndUserId(workspace.getId(), owner.getId()).orElseThrow();
                membership.setRole(WorkspaceRole.MEMBER);
                workspaceMemberRepository.saveAndFlush(membership);
                return null;
            });
            return WorkspaceAuditSlice.empty();
        });

        assertThatThrownBy(() -> auditService.export(owner.getId(), workspace.getId().toString(),
                "csv", null, null, null, null, null, null, null))
                .isInstanceOf(WorkspacePermissionDeniedException.class);

        TransactionTemplate restore = new TransactionTemplate(transactionManager);
        restore.execute(status -> {
            WorkspaceMemberEntity membership = workspaceMemberRepository
                    .findByWorkspaceIdAndUserId(workspace.getId(), owner.getId()).orElseThrow();
            membership.setRole(WorkspaceRole.OWNER);
            workspaceMemberRepository.saveAndFlush(membership);
            return null;
        });
        reset(boardApi);
        when(boardApi.findWorkspaceAuditSlice(any(WorkspaceAuditSliceQuery.class)))
                .thenReturn(WorkspaceAuditSlice.empty());
        WorkspaceAuditService.ExportBuffer buffer = auditService.export(owner.getId(),
                workspace.getId().toString(), "csv", null, null, null, null, null, null, null);
        buffer.close();
    }
}
