package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-069 H2 API integration test covering backlog LexoRank ordering, sprint CRUD/assignment/lifecycle,
 * unfinished-task completion disposition, anti-IDOR, archived guards, strict deserialization, and STOMP broadcasts.
 */
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.board.rate-limit.capacity=10000"
})
class BacklogAndSprintApiH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private MeterRegistry metrics;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID memberId;
    private UUID outsiderId;
    private UUID workspaceId;
    private UUID otherWorkspaceId;
    private UUID boardId;
    private UUID foreignBoardId;
    private UUID todoCol;
    private UUID inProgCol;
    private UUID doneCol;
    private UUID foreignTodoCol;

    @BeforeEach
    void setUp() throws Exception {
        memberId = insertUser("member");
        outsiderId = insertUser("outsider");
        workspaceId = insertWorkspace(memberId, "T069 WS");
        addMember(workspaceId, memberId, "OWNER");
        otherWorkspaceId = insertWorkspace(outsiderId, "Foreign WS");
        addMember(otherWorkspaceId, outsiderId, "OWNER");

        boardId = createBoard(workspaceId, "Scrum Board", memberId);
        todoCol = createColumn(boardId, "To Do", "TODO", memberId);
        inProgCol = createColumn(boardId, "In Progress", "IN_PROGRESS", memberId);
        doneCol = createColumn(boardId, "Done", "DONE", memberId);

        foreignBoardId = createBoard(otherWorkspaceId, "Foreign Board", outsiderId);
        foreignTodoCol = createColumn(foreignBoardId, "To Do", "TODO", outsiderId);
        clearInvocations(broadcaster);
    }

    @Test
    void reordersBacklogWithSingleRowUpdatePersistsAcrossReloadsAndAutoRebalancesDeepKeys() throws Exception {
        UUID taskA = createTask(todoCol, "Task A", 3, memberId);
        UUID taskB = createTask(todoCol, "Task B", 5, memberId);
        UUID taskC = createTask(todoCol, "Task C", 8, memberId);

        String rankABefore = backlogRankOf(taskA);
        String rankBBefore = backlogRankOf(taskB);

        // Initial backlog order: A, B, C (totalStoryPoints = 16).
        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(3))
                .andExpect(jsonPath("$.totalStoryPoints").value(16))
                .andExpect(jsonPath("$.items[0].id").value(taskA.toString()))
                .andExpect(jsonPath("$.items[1].id").value(taskB.toString()))
                .andExpect(jsonPath("$.items[2].id").value(taskC.toString()));

        clearInvocations(broadcaster);

        // Move task C strictly between A and B.
        MvcResult reorderRes = mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "taskId", taskC,
                                "previousTaskId", taskA,
                                "nextTaskId", taskB))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(taskC.toString()))
                .andExpect(jsonPath("$.rebalanced").value(false))
                .andReturn();

        String newRankC = json.readTree(reorderRes.getResponse().getContentAsString()).path("backlogRank").asText();
        assertThat(rankABefore).isLessThan(newRankC);
        assertThat(newRankC).isLessThan(rankBBefore);
        // Sibling rows untouched.
        assertThat(backlogRankOf(taskA)).isEqualTo(rankABefore);
        assertThat(backlogRankOf(taskB)).isEqualTo(rankBBefore);

        // Order persists as A, C, B.
        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(taskA.toString()))
                .andExpect(jsonPath("$.items[1].id").value(taskC.toString()))
                .andExpect(jsonPath("$.items[2].id").value(taskB.toString()));

        ArgumentCaptor<BoardMutationMessage> msgCaptor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster, atLeastOnce()).broadcast(msgCaptor.capture());
        assertThat(msgCaptor.getAllValues())
                .anyMatch(m -> m.type() == BoardMutationType.BACKLOG_UPDATED
                        && m.data().refresh().contains(BoardRefreshTarget.BACKLOG));

        // Prepend B before A -> order B, A, C.
        Map<String, Object> prependBody = new LinkedHashMap<>();
        prependBody.put("taskId", taskB);
        prependBody.put("previousTaskId", null);
        prependBody.put("nextTaskId", taskA);
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(prependBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rebalanced").value(false));

        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(taskB.toString()))
                .andExpect(jsonPath("$.items[1].id").value(taskA.toString()))
                .andExpect(jsonPath("$.items[2].id").value(taskC.toString()));

        // Force deep adjacent ranks (> 48 chars midpoint) to verify bounded auto-rebalance.
        String deepLeft = "000010" + "a".repeat(42);
        String deepRight = "000010" + "a".repeat(41) + "b";
        jdbc.update("UPDATE tasks SET backlog_rank = ? WHERE id = ?", deepLeft, taskB);
        jdbc.update("UPDATE tasks SET backlog_rank = ? WHERE id = ?", deepRight, taskA);
        jdbc.update("UPDATE tasks SET backlog_rank = '000020' WHERE id = ?", taskC);

        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "taskId", taskC,
                                "previousTaskId", taskB,
                                "nextTaskId", taskA))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rebalanced").value(true));

        assertThat(backlogRankOf(taskB)).isEqualTo("000010");
        assertThat(backlogRankOf(taskC)).isEqualTo("000020");
        assertThat(backlogRankOf(taskA)).isEqualTo("000030");
    }

    @Test
    void managesFullSprintLifecycleEnforcingSingleActiveSprintAndCompletionDisposition() throws Exception {
        UUID taskDone = createTask(todoCol, "Done Feature", 5, memberId);
        UUID taskOpen1 = createTask(todoCol, "Open Bug", 3, memberId);
        UUID taskOpen2 = createTask(todoCol, "Open Chore", 8, memberId);

        // Create Sprint 1 & Sprint 2.
        UUID sprint1 = createSprint(boardId, "<b>Sprint 1</b>", "Deliver auth & backlog",
                "2026-12-01", "2026-12-14", memberId);
        UUID sprint2 = createSprint(boardId, "Sprint 2", "Next milestone",
                "2026-12-15", "2026-12-28", memberId);

        // Sanitized name and valid patch.
        mockMvc.perform(patch("/api/v1/sprints/{sprintId}", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Sprint 1 — Core",
                                "goal", "Ship core backlog"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Sprint 1 — Core"))
                .andExpect(jsonPath("$.goal").value("Ship core backlog"));

        // Assign all 3 tasks to Sprint 1; remove taskOpen2 back to backlog, then re-assign it.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskDone, taskOpen1, taskOpen2)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(3))
                .andExpect(jsonPath("$.totalStoryPoints").value(16));

        // Backlog is now empty.
        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(0));

        // Remove taskOpen2 via DELETE /sprints/{id}/tasks -> returns to backlog with valid rank.
        mockMvc.perform(delete("/api/v1/sprints/{sprintId}/tasks", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskOpen2)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(2));

        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.items[0].id").value(taskOpen2.toString()));

        // Re-assign taskOpen2 back to Sprint 1 for completion testing.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskOpen2)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(3));

        // Start Sprint 1 -> ACTIVE.
        clearInvocations(broadcaster);
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.startedAt").isNotEmpty());

        ArgumentCaptor<BoardMutationMessage> sprintMsg = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster, atLeastOnce()).broadcast(sprintMsg.capture());
        assertThat(sprintMsg.getAllValues()).anyMatch(m -> m.type() == BoardMutationType.SPRINT_UPDATED);

        // Starting Sprint 2 while Sprint 1 is ACTIVE -> 409 ACTIVE_SPRINT_EXISTS.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint2)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_SPRINT_EXISTS"));

        // Completing PLANNED Sprint 2 -> 409 INVALID_SPRINT_STATE.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint2)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("unfinishedAction", "MOVE_TO_BACKLOG"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_SPRINT_STATE"));

        // Move taskDone -> IN_PROGRESS -> DONE (records transitions too!).
        moveTask(taskDone, inProgCol, memberId);
        moveTask(taskDone, doneCol, memberId);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_status_transitions WHERE task_id = ?", Long.class, taskDone))
                .isEqualTo(3L);

        // Complete Sprint 1 moving unfinished tasks to Sprint 2.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "unfinishedAction", "MOVE_TO_NEXT_SPRINT",
                                "targetSprintId", sprint2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sprint.status").value("COMPLETED"))
                .andExpect(jsonPath("$.completedTaskCount").value(1))
                .andExpect(jsonPath("$.completedStoryPoints").value(5))
                .andExpect(jsonPath("$.movedTaskCount").value(2))
                .andExpect(jsonPath("$.movedStoryPoints").value(11))
                .andExpect(jsonPath("$.targetSprintId").value(sprint2.toString()));

        // taskDone stays linked to completed Sprint 1; open tasks moved to Sprint 2.
        assertThat(sprintIdOf(taskDone)).isEqualTo(sprint1);
        assertThat(sprintIdOf(taskOpen1)).isEqualTo(sprint2);
        assertThat(sprintIdOf(taskOpen2)).isEqualTo(sprint2);

        // Start Sprint 2 now succeeds; complete with MOVE_TO_BACKLOG returns open tasks to backlog.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint2)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint2)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("unfinishedAction", "MOVE_TO_BACKLOG"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedTaskCount").value(0))
                .andExpect(jsonPath("$.movedTaskCount").value(2));

        assertThat(sprintIdOf(taskOpen1)).isNull();
        assertThat(sprintIdOf(taskOpen2)).isNull();
        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.totalStoryPoints").value(11));

        // Metrics were recorded.
        assertThat(metrics.counter("devflow.board.sprints", "action", "start", "outcome", "conflict").count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(metrics.counter("devflow.board.sprints", "action", "complete", "outcome", "success").count())
                .isGreaterThanOrEqualTo(2.0);
    }

    @Test
    void rejectsForeignIdorInvalidAnchorsBadEnumsAndArchivedBoards() throws Exception {
        UUID taskA = createTask(todoCol, "Task A", 2, memberId);
        UUID taskB = createTask(todoCol, "Task B", 3, memberId);
        UUID foreignTask = createTask(foreignTodoCol, "Foreign Task", 1, outsiderId);
        UUID sprint1 = createSprint(boardId, "Sprint Alpha", null, null, null, memberId);
        UUID foreignSprint = createSprint(foreignBoardId, "Foreign Sprint", null, null, null, outsiderId);

        // Anti-IDOR: outsider gets generic 404 on backlog, sprints, and mutations.
        mockMvc.perform(get("/api/v1/boards/{boardId}/backlog", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound());

        // Cross-board task anchor -> 404.
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "taskId", taskA,
                                "previousTaskId", foreignTask))))
                .andExpect(status().isNotFound());

        // Reversed anchors -> 400 INVALID_ANCHOR.
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "taskId", taskA,
                                "previousTaskId", taskB,
                                "nextTaskId", taskB))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ANCHOR"));

        // Invalid date range on create -> 400 INVALID_DATE_RANGE.
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "Inverted",
                                "startDate", "2026-12-20",
                                "endDate", "2026-12-10"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        // Numeric enum ordinal rejected strictly (BoardJacksonConfiguration).
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"unfinishedAction\": 0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Missing targetSprintId for MOVE_TO_NEXT_SPRINT -> 400 TARGET_SPRINT_REQUIRED.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TARGET_SPRINT_REQUIRED"));

        // Foreign targetSprintId -> 404.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "unfinishedAction", "MOVE_TO_NEXT_SPRINT",
                                "targetSprintId", foreignSprint))))
                .andExpect(status().isNotFound());

        // Archive board -> mutations rejected with 409 BOARD_ARCHIVED.
        mockMvc.perform(patch("/api/v1/boards/{boardId}", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("archived", true))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Blocked Sprint"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));

        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskId", taskB, "nextTaskId", taskA))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void enforcesReviewEdgeCasesForNullNeighborRanksCompletedSprintsDatesArchiveRestoreAndPayloadLimit()
            throws Exception {
        UUID taskA = createTask(todoCol, "Task A", 3, memberId);
        UUID taskB = createTask(todoCol, "Task B", 5, memberId);
        UUID taskC = createTask(todoCol, "Task C", 2, memberId);

        // B2: Reordering relative to a backlog neighbor whose backlog_rank is NULL triggers clean rebalance.
        // With NULLS LAST ordering, setting taskA to NULL places it at the tail: [taskB ("000020"), taskC ("000030"), taskA (NULL)].
        jdbc.update("UPDATE tasks SET backlog_rank = NULL WHERE id = ?", taskA);
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "taskId", taskC,
                                "previousTaskId", taskB,
                                "nextTaskId", taskA))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rebalanced").value(true));

        assertThat(backlogRankOf(taskB)).isNotBlank();
        assertThat(backlogRankOf(taskC)).isNotBlank();
        assertThat(backlogRankOf(taskA)).isNotBlank();
        assertThat(backlogRankOf(taskB)).isLessThan(backlogRankOf(taskC));
        assertThat(backlogRankOf(taskC)).isLessThan(backlogRankOf(taskA));

        // Also verify left-neighbor NULL rank (previousTaskId has NULL rank, nextTaskId = null).
        jdbc.update("UPDATE tasks SET backlog_rank = NULL WHERE id = ?", taskA);
        Map<String, Object> afterNullBody = new LinkedHashMap<>();
        afterNullBody.put("taskId", taskC);
        afterNullBody.put("previousTaskId", taskA);
        afterNullBody.put("nextTaskId", null);
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(afterNullBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rebalanced").value(true));
        assertThat(backlogRankOf(taskA)).isNotBlank();
        assertThat(backlogRankOf(taskA)).isLessThan(backlogRankOf(taskC));

        // W1: Strict LocalDate deserialization rejects numeric and array coercion across POST/PATCH/start.
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad Numeric\",\"startDate\":12345}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad Array\",\"startDate\":[2026,12,1]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        // Out-of-range years rejected with 400 INVALID_DATE_RANGE.
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad Year\",\"startDate\":\"+10000-01-01\",\"endDate\":\"+10000-01-14\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Zero Year\",\"startDate\":\"0000-01-01\",\"endDate\":\"0000-01-10\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        UUID sprint1 = createSprint(boardId, "Sprint 1", "Initial", "2026-12-01", "2026-12-14", memberId);
        UUID sprint2 = createSprint(boardId, "Sprint 2", "Follow-up", "2026-12-15", "2026-12-28", memberId);

        mockMvc.perform(patch("/api/v1/sprints/{sprintId}", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":12345}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(patch("/api/v1/sprints/{sprintId}", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endDate\":[2026,12,14]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":12345}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endDate\":[2026,12,14]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // W6: Assign tasks A & B to Sprint 1, verify single-task DELETE /sprints/{sprintId}/tasks/{taskId}.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskA, taskB)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(2));

        // W6: Reordering a sprint-assigned task -> 409 TASK_NOT_IN_BACKLOG.
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskId", taskA, "nextTaskId", taskC))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_NOT_IN_BACKLOG"));

        // W6: Single-task path-variable removal endpoint returns taskB to backlog.
        mockMvc.perform(delete("/api/v1/sprints/{sprintId}/tasks/{taskId}", sprint1, taskB)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTaskCount").value(1));
        assertThat(sprintIdOf(taskB)).isNull();

        // Start Sprint 1; Nit 2: clearing startDate/endDate to null on ACTIVE sprint -> 400 INVALID_DATE_RANGE.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/sprints/{sprintId}", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
        mockMvc.perform(patch("/api/v1/sprints/{sprintId}", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endDate\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        // W6: Self-targeting completeSprint -> 400 INVALID_TARGET_SPRINT.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "unfinishedAction", "MOVE_TO_NEXT_SPRINT",
                                "targetSprintId", sprint1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TARGET_SPRINT"));

        // W4 setup: assign taskArchivedInSprint to active sprint1 and archive it while non-DONE.
        UUID taskArchivedInSprint = createTask(todoCol, "Archived Sprint Task", 3, memberId);
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskArchivedInSprint)))))
                .andExpect(status().isOk());
        String archivedSprintTaskEtag = archiveTask(taskArchivedInSprint, memberId);

        // W6: Archived task cannot be reordered or assigned to a sprint -> 409 TASK_ARCHIVED.
        UUID archivedBacklogTask = createTask(todoCol, "Archived Backlog Task", 1, memberId);
        archiveTask(archivedBacklogTask, memberId);
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskId", archivedBacklogTask, "nextTaskId", taskC))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint2)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(archivedBacklogTask)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));

        // Move taskA to DONE so sprint1 has 0 active unfinished tasks -> Nit 3 verifies TASK_LISTS omitted on complete.
        moveTask(taskA, doneCol, memberId);
        clearInvocations(broadcaster);
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint1)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("unfinishedAction", "MOVE_TO_BACKLOG"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedTaskCount").value(1))
                .andExpect(jsonPath("$.movedTaskCount").value(0));

        ArgumentCaptor<BoardMutationMessage> completeCaptor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster, atLeastOnce()).broadcast(completeCaptor.capture());
        assertThat(completeCaptor.getAllValues())
                .filteredOn(m -> m.type() == BoardMutationType.SPRINT_UPDATED)
                .anySatisfy(m -> {
                    assertThat(m.data().refresh()).contains(BoardRefreshTarget.SPRINTS);
                    assertThat(m.data().refresh()).doesNotContain(BoardRefreshTarget.TASK_LISTS);
                });

        // B1: Reassigning DONE taskA from COMPLETED sprint1 into planned sprint2 -> 409 INVALID_SPRINT_STATE.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/tasks", sprint2)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("taskIds", List.of(taskA)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_SPRINT_STATE"));
        assertThat(sprintIdOf(taskA)).isEqualTo(sprint1);

        // W4: Restoring archived non-DONE task whose sprint is now COMPLETED unlinks sprintId & assigns backlogRank.
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/archive", taskArchivedInSprint)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", archivedSprintTaskEtag))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(false))
                .andExpect(jsonPath("$.sprintId").isEmpty())
                .andExpect(jsonPath("$.backlogRank").isNotEmpty());
        assertThat(sprintIdOf(taskArchivedInSprint)).isNull();
        assertThat(backlogRankOf(taskArchivedInSprint)).isNotBlank();

        // W6: Starting sprint2 and completing it targeting COMPLETED sprint1 -> 409 INVALID_TARGET_SPRINT.
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint2)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/sprints/{sprintId}/complete", sprint2)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "unfinishedAction", "MOVE_TO_NEXT_SPRINT",
                                "targetSprintId", sprint1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TARGET_SPRINT"));

        // W6: TaskRequestSizeLimitFilter enforces 413 PAYLOAD_TOO_LARGE on new sprint & backlog endpoints.
        String hugePayload = "{\"name\":\"Oversized\",\"goal\":\"" + "x".repeat(70_000) + "\"}";
        mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        mockMvc.perform(patch("/api/v1/boards/{boardId}/backlog/rank", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"padding\":\"" + "x".repeat(70_000) + "\"}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    private String archiveTask(UUID taskId, UUID actor) throws Exception {
        MvcResult getRes = mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        String etag = getRes.getResponse().getHeader("ETag");
        MvcResult archiveRes = mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", taskId)
                        .header("Authorization", bearer(actor))
                        .header("If-Match", etag))
                .andExpect(status().isOk()).andReturn();
        return archiveRes.getResponse().getHeader("ETag");
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, prefix + "-" + id + "@devflow.test", "User " + prefix);
        return id;
    }

    private UUID insertWorkspace(UUID ownerId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, name, "ws-" + id, ownerId);
        return id;
    }

    private void addMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }

    private UUID createBoard(UUID wsId, String name, UUID actor) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", wsId, "name", name))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }

    private UUID createColumn(UUID bId, String name, String category, UUID actor) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/boards/{boardId}/columns", bId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name, "statusCategory", category))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }

    private UUID createTask(UUID colId, String title, Integer points, UUID actor) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        if (points != null) {
            body.put("storyPoints", points);
        }
        MvcResult res = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", colId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn();
        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        assertThat(root.path("backlogRank").asText()).isNotBlank();
        return UUID.fromString(root.path("id").asText());
    }

    private UUID createSprint(UUID bId, String name, String goal, String startDate, String endDate, UUID actor)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        if (goal != null) body.put("goal", goal);
        if (startDate != null) body.put("startDate", startDate);
        if (endDate != null) body.put("endDate", endDate);
        MvcResult res = mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", bId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }

    private void moveTask(UUID taskId, UUID colId, UUID actor) throws Exception {
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/move", taskId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("columnId", colId, "position", 0))))
                .andExpect(status().isOk());
    }

    private String backlogRankOf(UUID taskId) {
        return jdbc.queryForObject("SELECT backlog_rank FROM tasks WHERE id = ?", String.class, taskId);
    }

    private UUID sprintIdOf(UUID taskId) {
        return jdbc.queryForObject("SELECT sprint_id FROM tasks WHERE id = ?", UUID.class, taskId);
    }
}
