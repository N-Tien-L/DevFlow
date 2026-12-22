package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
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
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-074 H2 API integration tests covering per-column soft WIP limits, task start/due schedule
 * CRUD + ETag-protected schedule PATCH, STOMP broadcasts, board schedule window queries, batch
 * dependency loading, IDOR guards, size limits, and Micrometer metrics.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=10000",
        "devflow.board.analytics.rate-limit.capacity=10000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
class BoardScheduleAndWipH2IntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider tokenProvider;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private EntityManagerFactory entityManagerFactory;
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

    @BeforeEach
    void setUp() throws Exception {
        memberId = insertUser("member");
        outsiderId = insertUser("outsider");
        workspaceId = insertWorkspace(memberId, "sched-ws");
        otherWorkspaceId = insertWorkspace(outsiderId, "foreign-ws");
        insertMember(workspaceId, memberId, "OWNER");
        insertMember(otherWorkspaceId, outsiderId, "OWNER");
        boardId = createBoard(memberId, workspaceId, "Delivery Board");
        otherBoardId = createBoard(outsiderId, otherWorkspaceId, "Foreign Board");
        todoColumnId = createColumn(memberId, boardId, "To Do", "TODO", null);
        inProgressColumnId = createColumn(memberId, boardId, "In Progress", "IN_PROGRESS", 2);
        doneColumnId = createColumn(memberId, boardId, "Done", "DONE", null);
        clearInvocations(broadcaster);
    }

    @Test
    void rawSqlInsertOnH2LeavesAdditiveScheduleAndWipColumnsNull() {
        UUID rawColId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Raw Column', 9, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, rawColId, boardId);
        UUID rawTaskId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, is_archived, version, created_at, updated_at)
                VALUES (?, ?, 'Raw Task', 0, 'MEDIUM', false, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, rawTaskId, rawColId);

        assertThat(jdbc.queryForObject("SELECT wip_limit FROM columns WHERE id = ?", Integer.class, rawColId))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT start_date FROM tasks WHERE id = ?", java.sql.Timestamp.class, rawTaskId))
                .isNull();
    }

    @Test
    void managesColumnWipLimitsAndKeepsKanbanOperationsSoftNonBlocking() throws Exception {
        // Initial column created with wipLimit=2 exposes it on GET board & columns.
        mockMvc.perform(get("/api/v1/boards/{boardId}/columns", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].wipLimit").doesNotExist())
                .andExpect(jsonPath("$[1].wipLimit").value(2));

        // Soft WIP semantics: creating 3 tasks and moving a 4th into a column with wipLimit=2 MUST succeed.
        UUID t1 = createTask(memberId, inProgressColumnId, Map.of("title", "WIP 1"));
        UUID t2 = createTask(memberId, inProgressColumnId, Map.of("title", "WIP 2"));
        UUID t3 = createTask(memberId, inProgressColumnId, Map.of("title", "WIP 3 exceeds soft limit"));
        UUID t4 = createTask(memberId, todoColumnId, Map.of("title", "Moved into overloaded column"));
        assertThat(List.of(t1, t2, t3, t4)).doesNotContainNull();

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/move", t4)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("columnId", inProgressColumnId, "position", 3))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.destinationColumnId").value(inProgressColumnId.toString()));

        // Schedule reports activeTaskCount=4, wipLimit=2, wipExceeded=true.
        mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                        .header("Authorization", bearer(memberId))
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.columns[1].columnId").value(inProgressColumnId.toString()))
                .andExpect(jsonPath("$.columns[1].wipLimit").value(2))
                .andExpect(jsonPath("$.columns[1].activeTaskCount").value(4))
                .andExpect(jsonPath("$.columns[1].wipExceeded").value(true));

        // Updating wipLimit broadcasts COLUMN_UPDATED with wipLimit in changedFields.
        clearInvocations(broadcaster);
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wipLimit\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wipLimit").value(5));

        ArgumentCaptor<BoardMutationMessage> captor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.COLUMN_UPDATED);
        assertThat(captor.getValue().data().changedFields()).contains("wipLimit");
        assertThat(captor.getValue().data().refresh()).contains(BoardRefreshTarget.COLUMNS);

        // Renaming without wipLimit preserves existing wipLimit=5.
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Doing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Doing"))
                .andExpect(jsonPath("$.wipLimit").value(5));

        // Explicit wipLimit: null clears WIP limit and broadcasts COLUMN_UPDATED.
        clearInvocations(broadcaster);
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wipLimit\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wipLimit").doesNotExist());

        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.COLUMN_UPDATED);
        assertThat(captor.getValue().data().changedFields()).contains("wipLimit");

        // Rejects invalid bounds and non-integers (0, -1, 501, 2.5, "3") with 400 INVALID_WIP_LIMIT.
        for (String invalidBody : List.of(
                "{\"wipLimit\":0}",
                "{\"wipLimit\":-1}",
                "{\"wipLimit\":501}",
                "{\"wipLimit\":2.5}",
                "{\"wipLimit\":\"3\"}")) {
            mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                            .header("Authorization", bearer(memberId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalidBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_WIP_LIMIT"));
        }

        mockMvc.perform(post("/api/v1/boards/{boardId}/columns", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"statusCategory\":\"TODO\",\"wipLimit\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WIP_LIMIT"));

        // Foreign column -> generic 404 (no IDOR).
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wipLimit\":3}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Oversized column PATCH payload rejected by TaskRequestSizeLimitFilter.
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "x".repeat(70_000) + "\"}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archived board rejects WIP limit mutation -> 409 BOARD_ARCHIVED.
        mockMvc.perform(patch("/api/v1/boards/{boardId}", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"archived\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/columns/{columnId}", inProgressColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wipLimit\":3}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));

        // Micrometer counter recorded both success and invalid WIP updates.
        assertThat(meterRegistry.find("devflow.board.wip.updates").tag("outcome", "success").counter())
                .isNotNull();
        assertThat(meterRegistry.find("devflow.board.wip.updates").tag("outcome", "success").counter().count())
                .isGreaterThanOrEqualTo(3.0);
        assertThat(meterRegistry.find("devflow.board.wip.updates").tag("outcome", "invalid").counter())
                .isNotNull();
    }

    @Test
    void validatesStartAndDueDatesAcrossCreatePutAndSchedulePatchWithEtagConcurrency() throws Exception {
        // Create task with startDate <= dueDate.
        MvcResult created = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Release planning",
                                "startDate", "2026-12-05T09:00:00Z",
                                "dueDate", "2026-12-12T17:00:00Z"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.startDate").value("2026-12-05T09:00:00Z"))
                .andExpect(jsonPath("$.dueDate").value("2026-12-12T17:00:00Z"))
                .andReturn();
        UUID taskId = UUID.fromString(readJson(created).get("id").asText());

        // Task list item also exposes startDate.
        mockMvc.perform(get("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].startDate").value("2026-12-05T09:00:00Z"));

        // Create rejects inverted range (startDate > dueDate) and out-of-range year.
        mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Inverted",
                                "startDate", "2026-12-15T00:00:00Z",
                                "dueDate", "2026-12-10T00:00:00Z"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Year 0\",\"startDate\":\"0000-01-01T00:00:00Z\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", todoColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Numeric coercion\",\"startDate\":1700000000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // PUT omitting startDate preserves existing startDate and validates against new dueDate.
        Map<String, Object> badPut = new LinkedHashMap<>();
        badPut.put("title", "Release planning");
        badPut.put("priority", "MEDIUM");
        badPut.put("dueDate", "2026-12-01T00:00:00Z"); // earlier than preserved 2026-12-05 startDate
        mockMvc.perform(put("/api/v1/tasks/{taskId}", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 0))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(badPut)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        // PATCH /schedule requires If-Match.
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2026-12-06T09:00:00Z\"}"))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));

        // Stale ETag -> 412 TASK_CHANGED.
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 99))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2026-12-06T09:00:00Z\"}"))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("TASK_CHANGED"));

        // Matching ETag updates both dates, increments version, returns new ETag, broadcasts CARD_UPDATED.
        clearInvocations(broadcaster);
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 0))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2026-12-06T09:00:00Z\",\"dueDate\":\"2026-12-14T18:00:00Z\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", taskEtag(taskId, 1)))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.startDate").value("2026-12-06T09:00:00Z"))
                .andExpect(jsonPath("$.dueDate").value("2026-12-14T18:00:00Z"));

        ArgumentCaptor<BoardMutationMessage> captor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.CARD_UPDATED);
        assertThat(captor.getValue().data().changedFields()).containsExactlyInAnyOrder("startDate", "dueDate");

        // Independent clear of startDate preserves dueDate.
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.startDate").doesNotExist())
                .andExpect(jsonPath("$.dueDate").value("2026-12-14T18:00:00Z"));

        // Rejects inverted range, empty patch, unknown fields, foreign task, oversized body, archived task.
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"startDate\":\"2026-12-20T00:00:00Z\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMPTY_PATCH"));

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Injected\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FIELDS"));

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(outsiderId))
                        .header("If-Match", taskEtag(taskId, 2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dueDate\":null}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 2))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"extra\":\"" + "x".repeat(70_000) + "\"}"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archive task then reject schedule PATCH with 409 TASK_ARCHIVED.
        mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 2)))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/tasks/{taskId}/schedule", taskId)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(taskId, 3))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dueDate\":null}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
    }

    @Test
    void queriesBoardScheduleWindowWithOverlapsMilestonesDependenciesUnscheduledAndBounds() throws Exception {
        // 1) Task spanning before window into window.
        UUID spanInto = createTask(memberId, todoColumnId, Map.of(
                "title", "Span Into Window",
                "startDate", "2026-11-25T00:00:00Z",
                "dueDate", "2026-12-03T12:00:00Z"));
        // 2) Task fully inside window (blocked by spanInto + a DONE task that should NOT appear in blockedByTaskIds).
        UUID inside = createTask(memberId, inProgressColumnId, Map.of(
                "title", "Inside Window",
                "startDate", "2026-12-05T08:00:00Z",
                "dueDate", "2026-12-10T18:00:00Z"));
        // 3) Single-date due-only milestone inside window.
        UUID dueOnly = createTask(memberId, inProgressColumnId, Map.of(
                "title", "Due Milestone",
                "dueDate", "2026-12-15T00:00:00Z"));
        // 4) Single-date start-only milestone inside window.
        UUID startOnly = createTask(memberId, inProgressColumnId, Map.of(
                "title", "Start Milestone",
                "startDate", "2026-12-20T00:00:00Z"));
        // 5) Task spanning entire window.
        UUID spanningAll = createTask(memberId, todoColumnId, Map.of(
                "title", "Quarter Initiative",
                "startDate", "2026-11-01T00:00:00Z",
                "dueDate", "2027-01-15T00:00:00Z"));
        // 6) Outside window (before & after).
        createTask(memberId, todoColumnId, Map.of(
                "title", "Before Window",
                "startDate", "2026-11-01T00:00:00Z",
                "dueDate", "2026-11-30T23:59:59Z"));
        createTask(memberId, todoColumnId, Map.of(
                "title", "After Window",
                "startDate", "2027-01-01T00:00:00Z",
                "dueDate", "2027-01-05T00:00:00Z"));
        // 7) Unscheduled active tasks (2) + DONE blocker (unscheduled -> makes 3 unscheduled).
        createTask(memberId, todoColumnId, Map.of("title", "Unscheduled 1"));
        createTask(memberId, todoColumnId, Map.of("title", "Unscheduled 2"));
        UUID doneBlocker = createTask(memberId, doneColumnId, Map.of("title", "Completed Blocker"));
        // 8) Archived scheduled task (must be excluded).
        UUID archivedScheduled = createTask(memberId, todoColumnId, Map.of(
                "title", "Archived Scheduled",
                "startDate", "2026-12-08T00:00:00Z",
                "dueDate", "2026-12-09T00:00:00Z"));
        mockMvc.perform(put("/api/v1/tasks/{taskId}/archive", archivedScheduled)
                        .header("Authorization", bearer(memberId))
                        .header("If-Match", taskEtag(archivedScheduled, 0)))
                .andExpect(status().isOk());

        // Links: spanInto BLOCKS inside (active), doneBlocker BLOCKS inside (DONE -> not blocking).
        createLink(memberId, spanInto, "BLOCKS", inside);
        createLink(memberId, doneBlocker, "BLOCKS", inside);

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        MvcResult result = mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                        .header("Authorization", bearer(memberId))
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                .andExpect(jsonPath("$.from").value("2026-12-01"))
                .andExpect(jsonPath("$.to").value("2026-12-31"))
                .andExpect(jsonPath("$.unscheduledCount").value(3))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.tasks.length()").value(5))
                // Ordered by effectiveStart ascending: spanningAll (Nov 1), spanInto (Nov 25), inside (Dec 5), dueOnly (Dec 15), startOnly (Dec 20).
                .andExpect(jsonPath("$.tasks[0].id").value(spanningAll.toString()))
                .andExpect(jsonPath("$.tasks[1].id").value(spanInto.toString()))
                .andExpect(jsonPath("$.tasks[2].id").value(inside.toString()))
                .andExpect(jsonPath("$.tasks[2].blocked").value(true))
                .andExpect(jsonPath("$.tasks[2].blockedByCount").value(1))
                .andExpect(jsonPath("$.tasks[2].blockedByTaskIds.length()").value(1))
                .andExpect(jsonPath("$.tasks[2].blockedByTaskIds[0]").value(spanInto.toString()))
                .andExpect(jsonPath("$.tasks[3].id").value(dueOnly.toString()))
                .andExpect(jsonPath("$.tasks[3].startDate").doesNotExist())
                .andExpect(jsonPath("$.tasks[3].dueDate").value("2026-12-15T00:00:00Z"))
                .andExpect(jsonPath("$.tasks[4].id").value(startOnly.toString()))
                .andExpect(jsonPath("$.tasks[4].startDate").value("2026-12-20T00:00:00Z"))
                .andExpect(jsonPath("$.tasks[4].dueDate").doesNotExist())
                // Column WIP summary: inProgress has 3 active tasks vs wipLimit=2 -> wipExceeded=true.
                .andExpect(jsonPath("$.columns[1].activeTaskCount").value(3))
                .andExpect(jsonPath("$.columns[1].wipLimit").value(2))
                .andExpect(jsonPath("$.columns[1].wipExceeded").value(true))
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("Archived Scheduled");
        // Batch JPA link/label/assignee queries stay strictly bounded (zero N+1 across 5 tasks; +1 for T-064 workspace fence, +1 batched task_assignees).
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(5L);

        // Default window (omitting from/to) resolves to current UTC month.
        YearMonth currentUtcMonth = YearMonth.from(LocalDate.now(ZoneOffset.UTC));
        mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value(currentUtcMonth.atDay(1).toString()))
                .andExpect(jsonPath("$.to").value(currentUtcMonth.atEndOfMonth().toString()));

        // Exactly 366-day inclusive leap-year span succeeds.
        mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                        .header("Authorization", bearer(memberId))
                        .param("from", "2024-01-01")
                        .param("to", "2024-12-31"))
                .andExpect(status().isOk());

        // Span > 366 days, inverted range, and malformed dates -> 400 INVALID_DATE_RANGE.
        for (String[] pair : List.of(
                new String[]{"2026-01-01", "2027-01-02"},
                new String[]{"2026-12-20", "2026-12-10"},
                new String[]{"2026-02-30", "2026-03-01"},
                new String[]{"not-a-date", "2026-12-31"},
                new String[]{"0000-01-01", "0000-01-10"})) {
            mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", boardId)
                            .header("Authorization", bearer(memberId))
                            .param("from", pair[0])
                            .param("to", pair[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
        }

        // Foreign board -> generic 404 RESOURCE_NOT_FOUND.
        mockMvc.perform(get("/api/v1/boards/{boardId}/schedule", otherBoardId)
                        .header("Authorization", bearer(memberId))
                        .param("from", "2026-12-01")
                        .param("to", "2026-12-31"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Micrometer counters recorded success, invalid, and denied schedule requests.
        assertThat(meterRegistry.find("devflow.board.schedule.requests").tag("outcome", "success").counter())
                .isNotNull();
        assertThat(meterRegistry.find("devflow.board.schedule.requests").tag("outcome", "invalid").counter())
                .isNotNull();
        assertThat(meterRegistry.find("devflow.board.schedule.requests").tag("outcome", "denied").counter())
                .isNotNull();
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

    private UUID createColumn(UUID actorId, UUID bId, String name, String category, Integer wipLimit) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("statusCategory", category);
        if (wipLimit != null) {
            body.put("wipLimit", wipLimit);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/boards/{boardId}/columns", bId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(body)))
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

    private void createLink(UUID actorId, UUID taskId, String direction, UUID targetTaskId) throws Exception {
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskId)
                        .header("Authorization", bearer(actorId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("direction", direction, "targetTaskId", targetTaskId))))
                .andExpect(status().isCreated());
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

    private static String taskEtag(UUID taskId, long version) {
        return "\"task-" + taskId + "-v" + version + "\"";
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private JsonNode readJson(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
