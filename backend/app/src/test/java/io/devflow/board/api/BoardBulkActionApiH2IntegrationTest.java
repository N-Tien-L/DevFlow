package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.TaskStatusChangedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * T-068 H2 API integration tests covering bounded multi-select bulk actions:
 * MOVE, ASSIGN, PRIORITY, ARCHIVE/RESTORE, partial per-item failure outcomes, 50-task batch cap,
 * invalid target rejection, archived/foreign boards, after-commit TaskStatusChangedEvent emission,
 * single coalesced BOARD_BULK_MUTATED STOMP frame, payload limit, rate limit, and metrics.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=15",
        "devflow.board.tasks.max-per-column=5"
})
@AutoConfigureMockMvc
@Import(BoardBulkActionApiH2IntegrationTest.EventCaptureConfig.class)
class BoardBulkActionApiH2IntegrationTest {

    @TestConfiguration
    static class EventCaptureConfig {
        @Bean
        StatusChangedCollector statusChangedCollector() {
            return new StatusChangedCollector();
        }
    }

    static class StatusChangedCollector {
        private final List<TaskAssignedEvent> assignments = new CopyOnWriteArrayList<>();

        @EventListener
        public void onAssignment(TaskAssignedEvent event) {
            assignments.add(event);
        }

        private final List<TaskStatusChangedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void onStatusChanged(TaskStatusChangedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
            assignments.clear();
        }

        List<TaskStatusChangedEvent> events() {
            return List.copyOf(events);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;
    @Autowired private StatusChangedCollector statusEvents;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID workspaceId;
    private UUID memberId;
    private UUID teammateId;
    private UUID outsiderId;
    private UUID boardId;
    private UUID otherBoardId;
    private UUID todoColumnId;
    private UUID inProgressColumnId;
    private UUID doneColumnId;
    private UUID otherBoardColumnId;

    @BeforeEach
    void setUp() {
        clearInvocations(broadcaster);
        statusEvents.clear();
        memberId = insertUser();
        teammateId = insertUser();
        outsiderId = insertUser();
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        otherBoardId = UUID.randomUUID();
        todoColumnId = UUID.randomUUID();
        inProgressColumnId = UUID.randomUUID();
        doneColumnId = UUID.randomUUID();
        otherBoardColumnId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Bulk WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspaceId, "bulk-" + workspaceId, memberId);
        insertMember(workspaceId, memberId, "OWNER");
        insertMember(workspaceId, teammateId, "MEMBER");

        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Bulk Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, boardId, workspaceId);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Other Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, otherBoardId, workspaceId);

        insertColumn(todoColumnId, boardId, "To Do", 0, "TODO");
        insertColumn(inProgressColumnId, boardId, "In Progress", 1, "IN_PROGRESS");
        insertColumn(doneColumnId, boardId, "Done", 2, "DONE");
        insertColumn(otherBoardColumnId, otherBoardId, "Other Todo", 0, "TODO");
    }

    @Test
    void bulkMoveUpdatesPositionsEmitsStatusChangedEventsAndBroadcastsOneCoalescedStompFrame() throws Exception {
        UUID task1 = insertTask(todoColumnId, "Secret Title One", 0, false);
        UUID task2 = insertTask(todoColumnId, "Secret Title Two", 1, false);
        UUID task3 = insertTask(todoColumnId, "Remaining Task", 2, false);
        UUID archivedTask = insertTask(todoColumnId, "Archived Task", 3, true);
        UUID foreignTask = insertTask(otherBoardColumnId, "Foreign Task", 0, false);
        double metricBefore = bulkMetric("move", "partial");

        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "MOVE",
                                "taskIds", List.of(
                                        task1.toString(),
                                        task2.toString(),
                                        archivedTask.toString(),
                                        foreignTask.toString()),
                                "destinationColumnId", doneColumnId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                .andExpect(jsonPath("$.action").value("MOVE"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(2))
                .andExpect(jsonPath("$.results[0].taskId").value(task1.toString()))
                .andExpect(jsonPath("$.results[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.results[1].taskId").value(task2.toString()))
                .andExpect(jsonPath("$.results[1].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.results[2].taskId").value(archivedTask.toString()))
                .andExpect(jsonPath("$.results[2].status").value("FAILED"))
                .andExpect(jsonPath("$.results[2].errorCode").value("TASK_ARCHIVED"))
                .andExpect(jsonPath("$.results[3].taskId").value(foreignTask.toString()))
                .andExpect(jsonPath("$.results[3].status").value("FAILED"))
                .andExpect(jsonPath("$.results[3].errorCode").value("TASK_NOT_FOUND"));

        // Verify tasks moved with normalized positions in both source and destination.
        assertThat(jdbc.queryForObject("SELECT column_id FROM tasks WHERE id = ?", UUID.class, task1))
                .isEqualTo(doneColumnId);
        assertThat(jdbc.queryForObject("SELECT column_id FROM tasks WHERE id = ?", UUID.class, task2))
                .isEqualTo(doneColumnId);
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id = ?", Integer.class, task1)).isEqualTo(0);
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id = ?", Integer.class, task2)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id = ?", Integer.class, task3)).isEqualTo(0);

        // Two TaskStatusChangedEvents emitted after commit, and status transitions recorded for T-069 reports.
        assertThat(statusEvents.events()).hasSize(2);
        assertThat(statusEvents.events().stream().map(TaskStatusChangedEvent::taskId))
                .containsExactlyInAnyOrder(task1, task2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_status_transitions WHERE board_id = ? AND from_category = 'TODO' AND to_category = 'DONE' AND task_id IN (?, ?)",
                Long.class, boardId, task1, task2))
                .isEqualTo(2L);

        // Exactly ONE coalesced BOARD_BULK_MUTATED STOMP frame, and ZERO individual CARD_MOVED frames.
        verify(broadcaster, times(1)).broadcast(argThat(message ->
                message.type() == BoardMutationType.BOARD_BULK_MUTATED
                        && message.boardId().equals(boardId)
                        && message.data().affectedColumnIds().containsAll(List.of(todoColumnId, doneColumnId))
                        && message.data().refresh().containsAll(List.of(
                                BoardRefreshTarget.TASK_LISTS,
                                BoardRefreshTarget.TASK_DETAIL,
                                BoardRefreshTarget.ARCHIVE_DRAWER))));
        verify(broadcaster, never()).broadcast(argThat(message -> message.type() == BoardMutationType.CARD_MOVED));

        // Metrics incremented and audit rows contain zero task titles.
        assertThat(bulkMetric("move", "partial")).isEqualTo(metricBefore + 1.0);
        List<String> audits = jdbc.queryForList(
                "SELECT changed_fields FROM board_audit_events WHERE workspace_id = ?", String.class, workspaceId);
        assertThat(audits).isNotEmpty();
        assertThat(audits).allSatisfy(fields -> assertThat(fields).doesNotContain("Secret Title"));
    }

    @Test
    void bulkAssignPriorityAndArchiveRestoreWorkWithPartialOutcomesAndCapacityCheck() throws Exception {
        UUID task1 = insertTask(todoColumnId, "Alpha", 0, false);
        UUID task2 = insertTask(todoColumnId, "Beta", 1, false);
        UUID archivedTask = insertTask(todoColumnId, "Already Archived", 2, true);
        UUID missingTask = UUID.randomUUID();

        // Bulk PRIORITY with partial failures.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "PRIORITY",
                                "taskIds", List.of(task1.toString(), task2.toString(), archivedTask.toString(), missingTask.toString()),
                                "priority", "URGENT"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(2))
                .andExpect(jsonPath("$.results[2].errorCode").value("TASK_ARCHIVED"))
                .andExpect(jsonPath("$.results[3].errorCode").value("TASK_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, task1))
                .isEqualTo("URGENT");
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, task2))
                .isEqualTo("URGENT");

        // Bulk ASSIGN to teammate, then unassign with null assigneeId.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ASSIGN",
                                "taskIds", List.of(task1.toString(), task2.toString()),
                                "assigneeId", teammateId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(0));
        assertThat(jdbc.queryForObject("SELECT assignee_id FROM tasks WHERE id = ?", UUID.class, task1))
                .isEqualTo(teammateId);
        assertThat(statusEvents.assignments).extracting(TaskAssignedEvent::taskId)
                .containsExactlyInAnyOrder(task1, task2);

        // Repeating the assignment and assigning oneself must both be silent.
        for (UUID assignee : List.of(teammateId, memberId)) {
            mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                            .header("Authorization", bearer(memberId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "action", "ASSIGN", "taskIds", List.of(task1), "assigneeId", assignee))))
                    .andExpect(status().isOk());
        }
        assertThat(statusEvents.assignments).hasSize(2);

        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"ASSIGN\",\"taskIds\":[\"" + task1 + "\"],\"assigneeId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(1));
        assertThat(jdbc.queryForObject("SELECT assignee_id FROM tasks WHERE id = ?", UUID.class, task1)).isNull();

        // Bulk ARCHIVE (including already-archived task -> idempotent SUCCEEDED).
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ARCHIVE",
                                "taskIds", List.of(task1.toString(), archivedTask.toString()),
                                "archived", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(0));
        assertThat(jdbc.queryForObject("SELECT is_archived FROM tasks WHERE id = ?", Boolean.class, task1)).isTrue();
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id = ?", Integer.class, task2)).isEqualTo(0);

        // Fill column to cap (5 active tasks) so bulk restore reports TASK_LIMIT_REACHED on overflow.
        insertTask(todoColumnId, "Fill 1", 1, false);
        insertTask(todoColumnId, "Fill 2", 2, false);
        insertTask(todoColumnId, "Fill 3", 3, false);
        insertTask(todoColumnId, "Fill 4", 4, false);

        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ARCHIVE",
                                "taskIds", List.of(task1.toString()),
                                "archived", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(0))
                .andExpect(jsonPath("$.failedCount").value(1))
                .andExpect(jsonPath("$.results[0].errorCode").value("TASK_LIMIT_REACHED"));
    }

    @Test
    void rejectsInvalidBatchSizesInvalidTargetsArchivedBoardForeignWorkspaceAndRateLimits() throws Exception {
        UUID task1 = insertTask(todoColumnId, "Guard Task", 0, false);

        // 0 task IDs -> 400.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "PRIORITY",
                                "taskIds", List.of(),
                                "priority", "HIGH"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TASK_IDS"));

        // 51 task IDs -> 400.
        List<String> fiftyOne = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            fiftyOne.add(UUID.randomUUID().toString());
        }
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "PRIORITY",
                                "taskIds", fiftyOne,
                                "priority", "HIGH"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BULK_LIMIT_EXCEEDED"));

        // Destination column on another board -> 404 leaving tasks unchanged.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "MOVE",
                                "taskIds", List.of(task1.toString()),
                                "destinationColumnId", otherBoardColumnId.toString()))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT column_id FROM tasks WHERE id = ?", UUID.class, task1))
                .isEqualTo(todoColumnId);

        // Non-member assignee -> 400 leaving tasks unchanged.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ASSIGN",
                                "taskIds", List.of(task1.toString()),
                                "assigneeId", outsiderId.toString()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ASSIGNEE"));
        assertThat(jdbc.queryForObject("SELECT assignee_id FROM tasks WHERE id = ?", UUID.class, task1)).isNull();

        // Foreign outsider -> generic 404.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(outsiderId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "PRIORITY",
                                "taskIds", List.of(task1.toString()),
                                "priority", "LOW"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Oversized payload -> 413 PAYLOAD_TOO_LARGE.
        String hugePayload = "{\"action\":\"ARCHIVE\",\"taskIds\":[\"" + task1 + "\"]}" + " ".repeat(70_000);
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Archived board -> 409 BOARD_ARCHIVED.
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", boardId);
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "PRIORITY",
                                "taskIds", List.of(task1.toString()),
                                "priority", "LOW"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));

        // Rate limit -> 429 + Retry-After.
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", boardId);
        UUID throttled = insertUser();
        insertMember(workspaceId, throttled, "MEMBER");
        String auth = bearer(throttled);
        boolean rateLimited = false;
        for (int i = 0; i < 20; i++) {
            MvcResult res = mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                            .header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "action", "PRIORITY",
                                    "taskIds", List.of(task1.toString()),
                                    "priority", "MEDIUM"))))
                    .andReturn();
            if (res.getResponse().getStatus() == 429) {
                assertThat(res.getResponse().getHeader("Retry-After")).isNotBlank();
                JsonNode body = json.readTree(res.getResponse().getContentAsString());
                assertThat(body.get("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
                rateLimited = true;
                break;
            }
        }
        assertThat(rateLimited).isTrue();
    }

    @Test
    void handlesPartialBulkMoveCapacityOverflowDependentColumnStompAndDuplicateTaskIdDeduplication() throws Exception {
        // 1. Pre-fill doneColumn with 3 active tasks (max-per-column=5 -> room for exactly 2 more).
        UUID doneExisting1 = insertTask(doneColumnId, "Done Existing 1", 0, false);
        UUID doneExisting2 = insertTask(doneColumnId, "Done Existing 2", 1, false);
        UUID doneExisting3 = insertTask(doneColumnId, "Done Existing 3", 2, false);

        // 2. Create 4 tasks in todoColumn; task1 blocks a dependent task in inProgressColumn.
        UUID task1 = insertTask(todoColumnId, "Blocker Task", 0, false);
        UUID task2 = insertTask(todoColumnId, "Second Move", 1, false);
        UUID task3 = insertTask(todoColumnId, "Overflow One", 2, false);
        UUID task4 = insertTask(todoColumnId, "Overflow Two", 3, false);
        UUID dependentTask = insertTask(inProgressColumnId, "Dependent Task", 0, false);

        jdbc.update("""
                INSERT INTO task_links(id, board_id, blocker_task_id, blocked_task_id, created_by, created_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), boardId, task1, dependentTask, memberId);

        // 3. Submit duplicate task1 plus task2, task3, task4 -> deduplicated to 4 distinct IDs;
        //    task1 and task2 succeed, task3 and task4 fail with TASK_LIMIT_REACHED without rolling back task1/task2.
        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "MOVE",
                                "taskIds", List.of(
                                        task1.toString(),
                                        task1.toString(),
                                        task2.toString(),
                                        task3.toString(),
                                        task4.toString()),
                                "destinationColumnId", doneColumnId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(2))
                .andExpect(jsonPath("$.results[0].taskId").value(task1.toString()))
                .andExpect(jsonPath("$.results[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.results[1].taskId").value(task2.toString()))
                .andExpect(jsonPath("$.results[1].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.results[2].taskId").value(task3.toString()))
                .andExpect(jsonPath("$.results[2].status").value("FAILED"))
                .andExpect(jsonPath("$.results[2].errorCode").value("TASK_LIMIT_REACHED"))
                .andExpect(jsonPath("$.results[3].taskId").value(task4.toString()))
                .andExpect(jsonPath("$.results[3].status").value("FAILED"))
                .andExpect(jsonPath("$.results[3].errorCode").value("TASK_LIMIT_REACHED"));

        // Verify contiguous positions in destination column (0..4) and source column (0..1).
        List<UUID> doneOrder = jdbc.queryForList(
                "SELECT id FROM tasks WHERE column_id = ? AND is_archived = false ORDER BY position ASC, id ASC",
                UUID.class, doneColumnId);
        assertThat(doneOrder).containsExactly(doneExisting1, doneExisting2, doneExisting3, task1, task2);
        List<Integer> donePositions = jdbc.queryForList(
                "SELECT position FROM tasks WHERE column_id = ? AND is_archived = false ORDER BY position ASC",
                Integer.class, doneColumnId);
        assertThat(donePositions).containsExactly(0, 1, 2, 3, 4);

        List<UUID> todoOrder = jdbc.queryForList(
                "SELECT id FROM tasks WHERE column_id = ? AND is_archived = false ORDER BY position ASC, id ASC",
                UUID.class, todoColumnId);
        assertThat(todoOrder).containsExactly(task3, task4);
        List<Integer> todoPositions = jdbc.queryForList(
                "SELECT position FROM tasks WHERE column_id = ? AND is_archived = false ORDER BY position ASC",
                Integer.class, todoColumnId);
        assertThat(todoPositions).containsExactly(0, 1);

        // Verify coalesced BOARD_BULK_MUTATED includes dependent column (inProgressColumnId) because task1 crossed DONE.
        verify(broadcaster, times(1)).broadcast(argThat(message ->
                message.type() == BoardMutationType.BOARD_BULK_MUTATED
                        && message.boardId().equals(boardId)
                        && message.data().affectedColumnIds()
                                .containsAll(List.of(todoColumnId, doneColumnId, inProgressColumnId))));
    }

    @Test
    void bulkRestoreUnlinksUnfinishedTasksFromCompletedSprintsAndAssignsBacklogRank() throws Exception {
        UUID completedSprintId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sprints(id, board_id, name, status, created_by, created_at, updated_at)
                VALUES (?, ?, 'Completed Sprint', 'COMPLETED', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, completedSprintId, boardId, memberId);

        UUID archivedTodoInCompleted = insertTask(todoColumnId, "Unfinished Archived", 0, true);
        UUID archivedDoneInCompleted = insertTask(doneColumnId, "Done Archived", 0, true);
        jdbc.update("UPDATE tasks SET sprint_id = ?, backlog_rank = NULL WHERE id IN (?, ?)",
                completedSprintId, archivedTodoInCompleted, archivedDoneInCompleted);

        mvc.perform(post("/api/v1/boards/{boardId}/bulk-actions", boardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "action", "ARCHIVE",
                                "taskIds", List.of(archivedTodoInCompleted.toString(), archivedDoneInCompleted.toString()),
                                "archived", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeededCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(0));

        // Unfinished task restored from COMPLETED sprint is unlinked to backlog with a valid LexoRank.
        assertThat(jdbc.queryForObject("SELECT sprint_id FROM tasks WHERE id = ?", UUID.class, archivedTodoInCompleted))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT backlog_rank FROM tasks WHERE id = ?", String.class, archivedTodoInCompleted))
                .isNotBlank();

        // DONE task retains its historical COMPLETED sprint link for burndown/velocity accuracy.
        assertThat(jdbc.queryForObject("SELECT sprint_id FROM tasks WHERE id = ?", UUID.class, archivedDoneInCompleted))
                .isEqualTo(completedSprintId);

        verify(broadcaster, times(1)).broadcast(argThat(message ->
                message.type() == BoardMutationType.BOARD_BULK_MUTATED
                        && message.data().refresh().containsAll(List.of(
                                BoardRefreshTarget.TASK_LISTS,
                                BoardRefreshTarget.SPRINTS,
                                BoardRefreshTarget.BACKLOG))));
    }

    private double bulkMetric(String action, String outcome) {
        var counter = meters.find("devflow.board.bulk_actions")
                .tags("action", action, "outcome", outcome)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'User', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "bulk-" + id + "@devflow.test");
        return id;
    }

    private void insertMember(UUID wsId, UUID userId, String role) {
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), wsId, userId, role);
    }

    private void insertColumn(UUID id, UUID targetBoardId, String name, int position, String category) {
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, targetBoardId, name, position, category);
    }

    private UUID insertTask(UUID columnId, String title, int position, boolean archived) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, issue_type, is_archived, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', 'TASK', ?, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, columnId, title, position, archived);
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "bulk-" + userId + "@devflow.test", 0);
    }
}
