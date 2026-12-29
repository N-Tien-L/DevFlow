package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRecurringTaskScheduler;
import io.devflow.board.internal.BoardTaskTemplateService;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-075 PostgreSQL 17 + Flyway integration tests proving:
 * <ol>
 *   <li>Cyclic and chained automation rules halt strictly at {@code devflow.board.automation.max-depth = 2},
 *       recording {@code SKIPPED_DEPTH_LIMIT} and incrementing {@code devflow.board.automation.executions{outcome=depth_blocked}}.</li>
 *   <li>Concurrent polls and duplicate-slot retries of a due recurring schedule create strictly ONE task
 *       with its linked template checklist and ZERO duplicate tasks via {@code FOR UPDATE SKIP LOCKED} +
 *       {@code uq_recurring_task_run}.</li>
 * </ol>
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.board.rate-limit.capacity=10000",
        "devflow.board.automation.max-depth=2",
        "devflow.board.recurring.enabled=false"
})
class BoardAutomationRecursionAndRecurringPostgresIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t075_pg")
            .withUsername("devflow")
            .withPassword("devflow_t075");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private MeterRegistry metrics;
    @Autowired private BoardRecurringTaskScheduler recurringScheduler;

    private UUID ownerId;
    private UUID workspaceId;
    private UUID boardId;
    private UUID colStart;
    private UUID colA;
    private UUID colB;
    private UUID colC;

    @BeforeEach
    void setUp() throws Exception {
        ownerId = insertUser("pg-owner");
        workspaceId = insertWorkspace(ownerId, "PG Automation WS");
        addMember(workspaceId, ownerId, "OWNER");
        boardId = createBoard(workspaceId, "PG Automation Board", ownerId);
        colStart = createColumn(boardId, "Start", "TODO", ownerId);
        colA = createColumn(boardId, "Col A", "TODO", ownerId);
        colB = createColumn(boardId, "Col B", "IN_PROGRESS", ownerId);
        colC = createColumn(boardId, "Col C", "IN_REVIEW", ownerId);
    }

    @Test
    void haltsCyclicAutomationRuleChainStrictlyAtConfiguredMaxDepthTwo() throws Exception {
        // Cycle: Col A -> Col B -> Col C -> Col A (max-depth = 2)
        createMoveRule("A to B", colA, colB);
        createMoveRule("B to C", colB, colC);
        createMoveRule("C to A", colC, colA);

        MvcResult createdTask = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", colStart)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Cycle probe\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID taskId = UUID.fromString(json.readTree(createdTask.getResponse().getContentAsString()).path("id").asText());

        double blockedBefore = metrics.counter("devflow.board.automation.executions",
                "trigger", "task_moved_to_column", "action", "move_to_column", "outcome", "depth_blocked").count();

        // Move task into Col A: depth 0 (A->B) succeeds, depth 1 (B->C) succeeds, depth 2 (C->A) blocked!
        mockMvc.perform(patch("/api/v1/tasks/{taskId}/move", taskId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("columnId", colA, "position", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.task.columnId").value(colC.toString()))
                .andExpect(jsonPath("$.destinationColumnId").value(colC.toString()));

        MvcResult execRes = mockMvc.perform(get("/api/v1/boards/{boardId}/automation-rules/executions", boardId)
                        .header("Authorization", bearer(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andReturn();
        JsonNode logs = json.readTree(execRes.getResponse().getContentAsString());

        List<String> statuses = new ArrayList<>();
        for (JsonNode entry : logs) {
            statuses.add(entry.path("status").asText());
        }
        assertThat(statuses).containsExactlyInAnyOrder("SUCCEEDED", "SUCCEEDED", "SKIPPED_DEPTH_LIMIT");
        assertThat(metrics.counter("devflow.board.automation.executions",
                "trigger", "task_moved_to_column", "action", "move_to_column", "outcome", "depth_blocked").count())
                .isEqualTo(blockedBefore + 1.0);
    }

    @Test
    void concurrentPollsAndDuplicateSlotRetriesCreateStrictlyOneRecurringTaskWithChecklist() throws Exception {
        UUID bugTemplateId = BoardTaskTemplateService.builtInTemplateId(boardId, "BUG");
        Instant dueSlot = Instant.parse("2026-12-10T09:00:00Z");
        Instant runClock = Instant.parse("2026-12-13T10:00:00Z");

        MvcResult recRes = mockMvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", colStart,
                                "templateId", bugTemplateId,
                                "title", "Weekly Bug Triage",
                                "cadence", "WEEKLY",
                                "intervalValue", 1,
                                "dayOfWeek", 4,
                                "nextRunAt", dueSlot.toString()))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID scheduleId = UUID.fromString(json.readTree(recRes.getResponse().getContentAsString()).path("id").asText());

        // 1. Concurrently invoke runDueNow from 4 threads against PostgreSQL 17
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return recurringScheduler.runDueNow(runClock);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int totalCreated = 0;
            for (Future<Integer> future : futures) {
                totalCreated += future.get(20, TimeUnit.SECONDS);
            }
            assertThat(totalCreated).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // Verify strictly 1 task created with all 4 built-in Bug checklist items and 1 run receipt
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, colStart))
                .isEqualTo(1L);
        UUID createdTaskId = jdbc.queryForObject("SELECT id FROM tasks WHERE column_id = ?", UUID.class, colStart);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?", Long.class, createdTaskId))
                .isEqualTo(4L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_recurring_task_runs WHERE recurring_task_id = ?", Long.class, scheduleId))
                .isEqualTo(1L);
        Instant advancedNextRun = jdbc.queryForObject(
                "SELECT next_run_at FROM board_recurring_tasks WHERE id = ?", Timestamp.class, scheduleId).toInstant();
        assertThat(advancedNextRun).isAfter(runClock);

        // 2. Simulate a crash/retry for the EXACT SAME scheduled_for slot by rewinding next_run_at
        double dupBefore = metrics.counter("devflow.board.recurring.runs", "outcome", "duplicate_skipped").count();
        jdbc.update("UPDATE board_recurring_tasks SET next_run_at = ? WHERE id = ?",
                Timestamp.from(dueSlot), scheduleId);

        int retryCreated = recurringScheduler.runDueNow(runClock);
        assertThat(retryCreated).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, colStart))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_recurring_task_runs WHERE recurring_task_id = ?", Long.class, scheduleId))
                .isEqualTo(1L);
        assertThat(metrics.counter("devflow.board.recurring.runs", "outcome", "duplicate_skipped").count())
                .isEqualTo(dupBefore + 1.0);

        // Stale schedule reconciled strictly into the future
        Instant reconciledNext = jdbc.queryForObject(
                "SELECT next_run_at FROM board_recurring_tasks WHERE id = ?", Timestamp.class, scheduleId).toInstant();
        assertThat(reconciledNext).isAfter(runClock);
    }

    @Test
    void jdbcSavepointIsolatesRealPostgresSqlErrorInAutomationActionWithoutAbortingUserTransaction() throws Exception {
        // Install a real PostgreSQL BEFORE INSERT trigger that raises P0001 on sentinel comment content.
        jdbc.execute("""
                CREATE OR REPLACE FUNCTION t075_fail_comment_trigger() RETURNS trigger AS $$
                BEGIN
                    IF NEW.content LIKE '%FORCE_SQL_FAIL%' THEN
                        RAISE EXCEPTION 'simulated_comment_trigger_failure' USING ERRCODE = 'P0001';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql;
                """);
        jdbc.execute("""
                DROP TRIGGER IF EXISTS trg_t075_fail_comment ON task_comments;
                CREATE TRIGGER trg_t075_fail_comment
                    BEFORE INSERT ON task_comments
                    FOR EACH ROW EXECUTE FUNCTION t075_fail_comment_trigger();
                """);
        try {
            // Rule 1 will hit the PostgreSQL SQL trigger error inside the savepoint.
            mockMvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                            .header("Authorization", bearer(ownerId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "name", "Failing SQL Comment",
                                    "triggerType", "TASK_CREATED",
                                    "actionType", "ADD_COMMENT",
                                    "actionConfig", Map.of("content", "Auto note FORCE_SQL_FAIL")))))
                    .andExpect(status().isCreated());
            // Rule 2 runs after Rule 1 in the SAME transaction and MUST still succeed!
            mockMvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                            .header("Authorization", bearer(ownerId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "name", "Escalate After Failure",
                                    "triggerType", "TASK_CREATED",
                                    "actionType", "SET_PRIORITY",
                                    "actionConfig", Map.of("priority", "URGENT")))))
                    .andExpect(status().isCreated());

            double failedBefore = metrics.counter("devflow.board.automation.executions",
                    "trigger", "task_created", "action", "add_comment", "outcome", "failed").count();

            // Originating user task creation MUST commit cleanly (201 Created, zero 25P02 / UnexpectedRollbackException).
            MvcResult created = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", colStart)
                            .header("Authorization", bearer(ownerId))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"Survives automation SQL failure\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.priority").value("URGENT"))
                    .andReturn();
            UUID taskId = UUID.fromString(json.readTree(created.getResponse().getContentAsString()).path("id").asText());

            assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id = ?", String.class, taskId))
                    .isEqualTo("URGENT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_comments WHERE task_id = ?", Long.class, taskId))
                    .isZero();

            List<Map<String, Object>> execs = jdbc.queryForList(
                    "SELECT status, reason FROM board_automation_executions WHERE board_id = ? AND trigger_task_id = ?",
                    boardId, taskId);
            assertThat(execs).hasSize(2);
            assertThat(execs).anySatisfy(row -> {
                assertThat(row.get("status")).isEqualTo("FAILED");
                assertThat(row.get("reason")).isEqualTo("ACTION_EXECUTION_ERROR");
            });
            assertThat(execs).anySatisfy(row -> assertThat(row.get("status")).isEqualTo("SUCCEEDED"));
            assertThat(metrics.counter("devflow.board.automation.executions",
                    "trigger", "task_created", "action", "add_comment", "outcome", "failed").count())
                    .isEqualTo(failedBefore + 1.0);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_t075_fail_comment ON task_comments");
            jdbc.execute("DROP FUNCTION IF EXISTS t075_fail_comment_trigger()");
        }
    }

    @Test
    void archivedBoardWithManyDueSchedulesDoesNotStarveActiveBoardRecurringTasks() throws Exception {
        UUID archivedBoard = createBoard(workspaceId, "Archived Flood Board", ownerId);
        UUID archivedCol = createColumn(archivedBoard, "Backlog", "TODO", ownerId);

        Instant runClock = Instant.parse("2026-12-13T12:00:00Z");
        Instant earlierDue = Instant.parse("2026-12-01T08:00:00Z");
        Instant activeDue = Instant.parse("2026-12-12T08:00:00Z");

        // Insert 26 due schedules on the archived board with EARLIER next_run_at than the active board.
        for (int i = 0; i < 26; i++) {
            jdbc.update("""
                    INSERT INTO board_recurring_tasks(
                        board_id, column_id, title, cadence, interval_value, next_run_at, enabled, created_by)
                    VALUES (?, ?, ?, 'DAILY', 1, ?, true, ?)
                    """, archivedBoard, archivedCol, "Archived Schedule " + i,
                    Timestamp.from(earlierDue.plusSeconds(i)), ownerId);
        }
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", archivedBoard);

        // Insert 1 due schedule on the active board with a later next_run_at.
        mockMvc.perform(post("/api/v1/boards/{boardId}/recurring-tasks", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "columnId", colStart,
                                "title", "Active Board Unstarved Task",
                                "cadence", "DAILY",
                                "intervalValue", 1,
                                "nextRunAt", activeDue.toString()))))
                .andExpect(status().isCreated());

        int created = recurringScheduler.runDueNow(runClock);
        assertThat(created).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, colStart))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Long.class, archivedCol))
                .isZero();
    }

    private void createMoveRule(String name, UUID fromCol, UUID toCol) throws Exception {
        mockMvc.perform(post("/api/v1/boards/{boardId}/automation-rules", boardId)
                        .header("Authorization", bearer(ownerId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", name,
                                "triggerType", "TASK_MOVED_TO_COLUMN",
                                "triggerConfig", Map.of("columnId", fromCol),
                                "actionType", "MOVE_TO_COLUMN",
                                "actionConfig", Map.of("columnId", toCol)))))
                .andExpect(status().isCreated());
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'hash', ?, 'ACTIVE')",
                id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private UUID insertWorkspace(UUID owner, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, owner);
        return id;
    }

    private void addMember(UUID wsId, UUID userId, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, ?)", wsId, userId, role);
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
}
