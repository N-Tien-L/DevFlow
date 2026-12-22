package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.devflow.board.internal.TaskLinkService;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-066 H2 API & query-count integration tests covering directed blocking links, DFS cycle
 * detection, N+1-free blocked projections, STOMP invalidations, estimation PATCH/POST/PUT,
 * IDOR guards, and GDPR cleanup.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=10000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
class TaskDependenciesAndEstimationH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider tokenProvider;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private TaskLinkService taskLinkService;
    @Autowired private AccountCleanupProcessor accountCleanupProcessor;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID memberId;
    private UUID outsiderId;
    private UUID workspaceId;
    private UUID otherWorkspaceId;
    private UUID boardId;
    private UUID otherBoardId;
    private UUID todoColumnId;
    private UUID inProgressColumnId;
    private UUID doneColumnId;
    private UUID otherBoardColumnId;

    @BeforeEach
    void setUp() throws Exception {
        memberId = insertUser("member");
        outsiderId = insertUser("outsider");
        workspaceId = insertWorkspace(memberId, "dep-ws");
        otherWorkspaceId = insertWorkspace(outsiderId, "other-ws");
        insertMember(workspaceId, memberId, "OWNER");
        insertMember(otherWorkspaceId, outsiderId, "OWNER");
        boardId = createBoard(memberId, workspaceId, "Sprint Board");
        otherBoardId = createBoard(memberId, workspaceId, "Second Board");
        todoColumnId = createColumn(memberId, boardId, "To Do", "TODO");
        inProgressColumnId = createColumn(memberId, boardId, "In Progress", "IN_PROGRESS");
        doneColumnId = createColumn(memberId, boardId, "Done", "DONE");
        otherBoardColumnId = createColumn(memberId, otherBoardId, "Other To Do", "TODO");
        clearInvocations(broadcaster);
    }

    @Test
    void rawSqlInsertOnH2ReceivesTaskIssueTypeDefault() {
        UUID rawTaskId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, is_archived, version, created_at, updated_at)
                VALUES (?, ?, 'Raw SQL Task', 0, 'MEDIUM', false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, rawTaskId, todoColumnId);

        assertThat(jdbc.queryForObject("SELECT issue_type FROM tasks WHERE id = ?", String.class, rawTaskId))
                .isEqualTo("TASK");
        assertThat(jdbc.queryForObject("SELECT story_points FROM tasks WHERE id = ?", Integer.class, rawTaskId))
                .isNull();
    }

    @Test
    void createsListsAndDeletesDirectedBlockingLinksFromBothPerspectives() throws Exception {
        UUID taskA = createTask(memberId, todoColumnId, Map.of("title", "Task A"));
        UUID taskB = createTask(memberId, inProgressColumnId, Map.of("title", "Task B"));
        clearInvocations(broadcaster);

        MvcResult created = mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskB))))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.blockerTaskId").value(taskA.toString()))
                .andExpect(jsonPath("$.blockedTaskId").value(taskB.toString()))
                .andExpect(jsonPath("$.direction").value("BLOCKS"))
                .andExpect(jsonPath("$.target.taskId").value(taskB.toString()))
                .andReturn();
        UUID linkId = UUID.fromString(readJson(created).get("id").asText());

        // Task A sees Task B under blocks; Task B sees Task A under blockedBy with blocked=true.
        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false))
                .andExpect(jsonPath("$.blockedByCount").value(0))
                .andExpect(jsonPath("$.blocks.length()").value(1))
                .andExpect(jsonPath("$.blocks[0].linkId").value(linkId.toString()))
                .andExpect(jsonPath("$.blocks[0].taskId").value(taskB.toString()))
                .andExpect(jsonPath("$.blockedBy.length()").value(0));

        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", taskB)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true))
                .andExpect(jsonPath("$.blockedByCount").value(1))
                .andExpect(jsonPath("$.blocks.length()").value(0))
                .andExpect(jsonPath("$.blockedBy.length()").value(1))
                .andExpect(jsonPath("$.blockedBy[0].linkId").value(linkId.toString()))
                .andExpect(jsonPath("$.blockedBy[0].taskId").value(taskA.toString()));

        // STOMP broadcast CARD_LINKS_CHANGED targets both tasks' columns.
        ArgumentCaptor<BoardMutationMessage> captor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.CARD_LINKS_CHANGED);
        assertThat(captor.getValue().data().affectedColumnIds())
                .containsExactlyInAnyOrder(todoColumnId, inProgressColumnId);

        // Audit records LINK_CREATED.
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_audit_events WHERE resource_id = ? AND action = 'LINK_CREATED'",
                Long.class, taskA)).isEqualTo(1L);

        // Delete from Task B's endpoint succeeds and removes from both sides.
        clearInvocations(broadcaster);
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/links/{linkId}", taskB, linkId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", taskA).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocks.length()").value(0));
        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", taskB).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false))
                .andExpect(jsonPath("$.blockedByCount").value(0))
                .andExpect(jsonPath("$.blockedBy.length()").value(0));

        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.CARD_LINKS_CHANGED);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_audit_events WHERE resource_id = ? AND action = 'LINK_DELETED'",
                Long.class, taskB)).isEqualTo(1L);
    }

    @Test
    void rejectsDirectAndTransitiveCyclesSelfLinksDuplicatesCrossBoardAndIdorAccess() throws Exception {
        UUID taskA = createTask(memberId, todoColumnId, Map.of("title", "Node A"));
        UUID taskB = createTask(memberId, todoColumnId, Map.of("title", "Node B"));
        UUID taskC = createTask(memberId, todoColumnId, Map.of("title", "Node C"));
        UUID otherBoardTask = createTask(memberId, otherBoardColumnId, Map.of("title", "Foreign Board Task"));

        // Self-link -> 400 TASK_SELF_LINK
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskA))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TASK_SELF_LINK"));

        // Cross-board link -> generic 404 RESOURCE_NOT_FOUND (no IDOR leak)
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", otherBoardTask))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Build chain A -> B -> C (using both BLOCKS and BLOCKED_BY perspectives).
        UUID linkAB = createLink(memberId, taskA, "BLOCKS", taskB);
        createLink(memberId, taskC, "BLOCKED_BY", taskB);

        // Duplicate edge -> 409 TASK_LINK_ALREADY_EXISTS
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskB)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKED_BY", "targetTaskId", taskA))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_LINK_ALREADY_EXISTS"));

        // Direct cycle B -> A -> 422 TASK_DEPENDENCY_CYCLE
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskB)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskA))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TASK_DEPENDENCY_CYCLE"));

        // Transitive cycle C -> A (both via C BLOCKS A and via A BLOCKED_BY C) -> 422 TASK_DEPENDENCY_CYCLE
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskC)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskA))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TASK_DEPENDENCY_CYCLE"));
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKED_BY", "targetTaskId", taskC))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TASK_DEPENDENCY_CYCLE"));

        // Micrometer counter records cycle rejections.
        assertThat(meterRegistry.find("devflow.board.task_links")
                .tag("action", "create").tag("outcome", "cycle_rejected").counter()).isNotNull();
        assertThat(meterRegistry.find("devflow.board.task_links")
                .tag("action", "create").tag("outcome", "cycle_rejected").counter().count()).isGreaterThanOrEqualTo(3.0);

        // Unrelated task cannot delete linkAB -> 404.
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/links/{linkId}", taskC, linkAB)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNotFound());

        // Non-member IDOR checks on GET/POST/DELETE -> generic 404.
        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskC))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/links/{linkId}", taskA, linkAB)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_links WHERE board_id = ?", Long.class, boardId))
                .isEqualTo(2L);
    }

    @Test
    void enforcesPerDirectionCapacityCapAndArchivedGuards() throws Exception {
        UUID hub = createTask(memberId, todoColumnId, Map.of("title", "Hub"));
        for (int i = 0; i < 25; i++) {
            UUID target = createTask(memberId, inProgressColumnId, Map.of("title", "Target " + i));
            createLink(memberId, hub, "BLOCKS", target);
        }
        UUID twentySixth = createTask(memberId, inProgressColumnId, Map.of("title", "Target 26"));
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", hub)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", twentySixth))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_LINK_LIMIT_REACHED"));

        // Archived task blocks link create and delete with 409 TASK_ARCHIVED.
        UUID activeA = createTask(memberId, todoColumnId, Map.of("title", "Active A"));
        UUID activeB = createTask(memberId, todoColumnId, Map.of("title", "Active B"));
        UUID existingLink = createLink(memberId, activeA, "BLOCKS", activeB);
        String etagB = getTaskEtag(memberId, activeB);
        mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", activeB)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagB))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", activeA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", activeB))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/links/{linkId}", activeA, existingLink)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));

        // Archived board blocks mutations with 409 BOARD_ARCHIVED while reads still work.
        mockMvc.perform(patch("/api/v1/boards/{boardId}", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("archived", true))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/tasks/{taskId}/links", activeA).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", activeA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", twentySixth))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void updatesBlockedStatusAndBroadcastsDependentColumnsOnDoneMoveArchiveRestoreDeleteAndSkipsOnRollback()
            throws Exception {
        UUID blocker = createTask(memberId, todoColumnId, Map.of("title", "Blocker"));
        UUID dependent = createTask(memberId, inProgressColumnId, Map.of("title", "Dependent"));
        createLink(memberId, blocker, "BLOCKS", dependent);

        // Dependent starts blocked.
        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true))
                .andExpect(jsonPath("$.blockedByCount").value(1));

        // Moving blocker into DONE unblocks dependent and includes dependent's column in affectedColumnIds.
        clearInvocations(broadcaster);
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/move", blocker)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("columnId", doneColumnId, "position", 0))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false))
                .andExpect(jsonPath("$.blockedByCount").value(0));

        ArgumentCaptor<BoardMutationMessage> moveCaptor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(moveCaptor.capture());
        assertThat(moveCaptor.getValue().type()).isEqualTo(BoardMutationType.CARD_MOVED);
        assertThat(moveCaptor.getValue().data().affectedColumnIds())
                .containsExactlyInAnyOrder(todoColumnId, doneColumnId, inProgressColumnId);

        // Moving blocker back out of DONE re-blocks dependent and notifies dependent's column again.
        clearInvocations(broadcaster);
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/move", blocker)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("columnId", todoColumnId, "position", 0))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true))
                .andExpect(jsonPath("$.blockedByCount").value(1));
        verify(broadcaster).broadcast(moveCaptor.capture());
        assertThat(moveCaptor.getValue().data().affectedColumnIds()).contains(inProgressColumnId);

        // Archiving blocker unblocks dependent and notifies dependent's column.
        String blockerEtag = getTaskEtag(memberId, blocker);
        clearInvocations(broadcaster);
        MvcResult archivedResult = mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", blocker)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", blockerEtag))
                .andExpect(status().isOk())
                .andReturn();
        String archivedEtag = archivedResult.getResponse().getHeader("ETag");

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false))
                .andExpect(jsonPath("$.blockedByCount").value(0));
        verify(broadcaster).broadcast(moveCaptor.capture());
        assertThat(moveCaptor.getValue().type()).isEqualTo(BoardMutationType.CARD_ARCHIVED);
        assertThat(moveCaptor.getValue().data().affectedColumnIds()).contains(inProgressColumnId);

        // Restoring blocker re-blocks dependent and notifies dependent's column.
        clearInvocations(broadcaster);
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/archive", blocker)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", archivedEtag))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true))
                .andExpect(jsonPath("$.blockedByCount").value(1));
        verify(broadcaster).broadcast(moveCaptor.capture());
        assertThat(moveCaptor.getValue().type()).isEqualTo(BoardMutationType.CARD_RESTORED);
        assertThat(moveCaptor.getValue().data().affectedColumnIds()).contains(inProgressColumnId);

        // Rolled-back link creation persists nothing and emits zero STOMP frames.
        UUID taskX = createTask(memberId, todoColumnId, Map.of("title", "Rollback X"));
        UUID taskY = createTask(memberId, todoColumnId, Map.of("title", "Rollback Y"));
        clearInvocations(broadcaster);
        AuthenticatedActor actor = () -> memberId;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(actor, "test", List.of()));
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                taskLinkService.createLink(taskX, new CreateTaskLinkRequest(TaskLinkDirection.BLOCKS, taskY));
                status.setRollbackOnly();
            });
        } finally {
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(broadcaster);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_links WHERE blocker_task_id = ? AND blocked_task_id = ?",
                Long.class, taskX, taskY)).isZero();
    }

    @Test
    void listingTwentyTasksWithMultipleDependenciesUsesConstantQueryCountWithoutNPlusOne() throws Exception {
        UUID smallCol = createColumn(memberId, boardId, "Small Col", "TODO");
        UUID largeCol = createColumn(memberId, boardId, "Large Col", "IN_PROGRESS");

        List<UUID> blockers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            blockers.add(createTask(memberId, todoColumnId, Map.of("title", "Open Blocker " + i)));
        }
        UUID doneBlocker = createTask(memberId, doneColumnId, Map.of("title", "Done Blocker"));

        for (int i = 0; i < 2; i++) {
            UUID t = createTask(memberId, smallCol, Map.of("title", "Small Task " + i));
            createLink(memberId, blockers.get(0), "BLOCKS", t);
            createLink(memberId, blockers.get(1), "BLOCKS", t);
        }
        for (int i = 0; i < 20; i++) {
            UUID t = createTask(memberId, largeCol, Map.of("title", "Busy Task " + i));
            for (UUID blocker : blockers) {
                createLink(memberId, blocker, "BLOCKS", t);
            }
            // Done blocker should NOT count toward blockedByCount.
            createLink(memberId, doneBlocker, "BLOCKS", t);
        }

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        // Compare SQL statement counts for a 2-task page vs a 20-task page using size=25 so both
        // take the identical Spring Data pagination path without an extra count query on page boundary.
        stats.clear();
        mockMvc.perform(get("/api/v1/columns/{columnId}/tasks", smallCol)
                        .param("page", "0").param("size", "25")
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].blockedByCount").value(2))
                .andExpect(jsonPath("$.items[0].blocked").value(true));
        long smallPageStatements = stats.getPrepareStatementCount();

        stats.clear();
        MvcResult largeResult = mockMvc.perform(get("/api/v1/columns/{columnId}/tasks", largeCol)
                        .param("page", "0").param("size", "25")
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20))
                .andReturn();
        long largePageStatements = stats.getPrepareStatementCount();

        JsonNode items = readJson(largeResult).get("items");
        for (JsonNode item : items) {
            assertThat(item.get("blockedByCount").asInt()).isEqualTo(3);
            assertThat(item.get("blocked").asBoolean()).isTrue();
        }
        assertThat(smallPageStatements).isPositive();
        assertThat(largePageStatements).isEqualTo(smallPageStatements);
        assertThat(largePageStatements).isLessThanOrEqualTo(11L);
    }

    @Test
    void rejectsCycleSmugglingThroughArchivedIntermediateTask() throws Exception {
        UUID taskA = createTask(memberId, todoColumnId, Map.of("title", "Chain A"));
        UUID taskB = createTask(memberId, todoColumnId, Map.of("title", "Chain B"));
        UUID taskC = createTask(memberId, todoColumnId, Map.of("title", "Chain C"));

        createLink(memberId, taskA, "BLOCKS", taskB);
        createLink(memberId, taskB, "BLOCKS", taskC);

        // Archive middle node B; graph still contains A -> B -> C so restoring B cannot activate a cycle.
        String etagB = getTaskEtag(memberId, taskB);
        mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", taskB)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagB))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskC)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKS", "targetTaskId", taskA))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TASK_DEPENDENCY_CYCLE"));

        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", "BLOCKED_BY", "targetTaskId", taskC))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TASK_DEPENDENCY_CYCLE"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_links WHERE board_id = ?", Long.class, boardId))
                .isEqualTo(2L);
    }

    @Test
    void persistsAndValidatesIssueTypeAndStoryPointsAcrossPatchPostPutAndGet() throws Exception {
        // Default creation -> TASK / null.
        UUID defaultTask = createTask(memberId, todoColumnId, Map.of("title", "Default Estimation"));
        mockMvc.perform(get("/api/v1/tasks/{taskId}", defaultTask).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("TASK"))
                .andExpect(jsonPath("$.storyPoints").value(org.hamcrest.Matchers.nullValue()));

        // Additive creation with issueType + storyPoints.
        UUID featureTask = createTask(memberId, todoColumnId, Map.of(
                "title", "Feature Card",
                "issueType", "FEATURE",
                "storyPoints", 8));
        MvcResult detailResult = mockMvc.perform(get("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("FEATURE"))
                .andExpect(jsonPath("$.storyPoints").value(8))
                .andReturn();
        String etag = detailResult.getResponse().getHeader("ETag");

        // Column list includes issueType and storyPoints.
        mockMvc.perform(get("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[1].issueType").value("FEATURE"))
                .andExpect(jsonPath("$.items[1].storyPoints").value(8));

        // PATCH updates both issueType and storyPoints, returns new ETag, records audit and STOMP.
        clearInvocations(broadcaster);
        MvcResult patched = mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("issueType", "BUG", "storyPoints", 5))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("BUG"))
                .andExpect(jsonPath("$.storyPoints").value(5))
                .andExpect(header().exists("ETag"))
                .andReturn();
        String nextEtag = patched.getResponse().getHeader("ETag");
        assertThat(nextEtag).isNotEqualTo(etag);

        ArgumentCaptor<BoardMutationMessage> updateCaptor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(updateCaptor.capture());
        assertThat(updateCaptor.getValue().type()).isEqualTo(BoardMutationType.CARD_UPDATED);
        assertThat(updateCaptor.getValue().data().changedFields())
                .containsExactlyInAnyOrder("issueType", "storyPoints");

        // Partial PATCH omitting storyPoints preserves storyPoints=5.
        MvcResult partialType = mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", nextEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("issueType", "CHORE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("CHORE"))
                .andExpect(jsonPath("$.storyPoints").value(5))
                .andReturn();
        String etagAfterChore = partialType.getResponse().getHeader("ETag");

        // Explicit storyPoints: null clears storyPoints while preserving issueType=CHORE.
        Map<String, Object> clearBody = new LinkedHashMap<>();
        clearBody.put("storyPoints", null);
        MvcResult cleared = mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterChore)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(clearBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("CHORE"))
                .andExpect(jsonPath("$.storyPoints").value(org.hamcrest.Matchers.nullValue()))
                .andReturn();
        String etagAfterClear = cleared.getResponse().getHeader("ETag");

        // Rejects invalid Fibonacci storyPoints (4, 34, 0, 3.5), unknown issueType, null issueType,
        // unknown fields, empty patch, missing If-Match (428), stale If-Match (412), non-member (404).
        for (Object badPoints : List.of(0, -1, 4, 34, 3.5)) {
            mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                            .header("Authorization", bearer(memberId))
                            .header("If-Match", etagAfterClear)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("storyPoints", badPoints))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_STORY_POINTS"));
        }
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issueType\":\"EPIC\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issueType\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ISSUE_TYPE_REQUIRED"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Mass assign\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELDS"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMPTY_PATCH"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("storyPoints", 13))))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("storyPoints", 13))))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("TASK_CHANGED"));
        for (String malformedIfMatch : List.of(
                "not-an-etag",
                "*",
                "W/" + etagAfterClear,
                "\"task-" + defaultTask + "-v0\"")) {
            mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                            .header("Authorization", bearer(memberId))
                            .header("If-Match", malformedIfMatch)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("storyPoints", 13))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_IF_MATCH"));
        }
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(outsiderId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("storyPoints", 13))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // PUT with additive fields updates estimation; legacy PUT omitting them preserves existing estimation.
        MvcResult putWithEst = mockMvc.perform(put("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterClear)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Updated via PUT",
                                "priority", "HIGH",
                                "issueType", "BUG",
                                "storyPoints", 13))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("BUG"))
                .andExpect(jsonPath("$.storyPoints").value(13))
                .andReturn();
        String etagAfterPut = putWithEst.getResponse().getHeader("ETag");

        MvcResult legacyPut = mockMvc.perform(put("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", etagAfterPut)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Legacy PUT without estimation",
                                "priority", "LOW"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Legacy PUT without estimation"))
                .andExpect(jsonPath("$.issueType").value("BUG"))
                .andExpect(jsonPath("$.storyPoints").value(13))
                .andReturn();
        String currentEtag = legacyPut.getResponse().getHeader("ETag");

        // Explicit storyPoints: null on PUT clears storyPoints cleanly under strict deserialization.
        MvcResult clearPut = mockMvc.perform(put("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", currentEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Cleared via PUT\",\"priority\":\"LOW\",\"storyPoints\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issueType").value("BUG"))
                .andExpect(jsonPath("$.storyPoints").value(org.hamcrest.Matchers.nullValue()))
                .andReturn();
        currentEtag = clearPut.getResponse().getHeader("ETag");

        // Create rejects invalid storyPoints.
        mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("title", "Bad points", "storyPoints", 4))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_STORY_POINTS"));

        // Strict JSON token validation: reject floats (3.5, 5.0), strings ("5"), booleans, and numeric
        // enum ordinals (issueType: 1) across POST, PUT, and PATCH without coercion or truncation.
        for (String rawPoints : List.of("3.5", "5.0", "\"5\"", "true")) {
            mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                            .header("Authorization", bearer(memberId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"Bad token\",\"storyPoints\":" + rawPoints + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_STORY_POINTS"));
            mockMvc.perform(put("/api/v1/tasks/{taskId}", featureTask)
                            .header("Authorization", bearer(memberId))
                            .header("If-Match", currentEtag)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"Bad token\",\"priority\":\"HIGH\",\"storyPoints\":" + rawPoints + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_STORY_POINTS"));
            mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                            .header("Authorization", bearer(memberId))
                            .header("If-Match", currentEtag)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"storyPoints\":" + rawPoints + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_STORY_POINTS"));
        }
        mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Numeric enum\",\"issueType\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(put("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", currentEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Numeric enum\",\"priority\":\"HIGH\",\"issueType\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", featureTask)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", currentEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issueType\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void accountCleanupAnonymizesTaskLinkCreatorToDeletedUserId() throws Exception {
        UUID taskA = createTask(memberId, todoColumnId, Map.of("title", "Cleanup A"));
        UUID taskB = createTask(memberId, todoColumnId, Map.of("title", "Cleanup B"));
        UUID linkId = createLink(memberId, taskA, "BLOCKS", taskB);

        assertThat(jdbc.queryForObject("SELECT created_by FROM task_links WHERE id = ?", UUID.class, linkId))
                .isEqualTo(memberId);

        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> accountCleanupProcessor.enqueue(AccountCleanupKind.USER, memberId, memberId));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, memberId);

        assertThat(jdbc.queryForObject("SELECT created_by FROM task_links WHERE id = ?", UUID.class, linkId))
                .isEqualTo(DeletedUser.ID);
    }

    private UUID createLink(UUID actorId, UUID taskId, String direction, UUID targetTaskId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", direction, "targetTaskId", targetTaskId))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(readJson(result).get("id").asText());
    }

    private String getTaskEtag(UUID actorId, UUID taskId) throws Exception {
        return mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", bearer(actorId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("ETag");
    }

    private UUID createBoard(UUID actorId, UUID wsId, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("workspaceId", wsId, "name", name))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(readJson(result).get("id").asText());
    }

    private UUID createColumn(UUID actorId, UUID targetBoardId, String name, String statusCategory) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards/{boardId}/columns", targetBoardId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", name, "statusCategory", statusCategory))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(readJson(result).get("id").asText());
    }

    private UUID createTask(UUID actorId, UUID colId, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", colId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(readJson(result).get("id").asText());
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'test-hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private UUID insertWorkspace(UUID ownerId, String slugPrefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, slugPrefix, slugPrefix + "-" + id, ownerId);
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokenProvider.generateAccessToken(userId, userId + "@devflow.test");
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private JsonNode readJson(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
