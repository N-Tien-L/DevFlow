package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
 * T-069 PostgreSQL 17 + Flyway integration tests covering:
 * <ol>
 *   <li>Concurrent sprint-start serialization (exactly one 200, one 409 ACTIVE_SPRINT_EXISTS).</li>
 *   <li>Exact deterministic numeric verification of Cycle Time, Lead Time, CFD, Burndown, and Workload reports.</li>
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
        "devflow.board.analytics.rate-limit.capacity=10000"
})
class SprintConcurrencyAndReportsPostgresIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t069_reports")
            .withUsername("devflow")
            .withPassword("devflow_t069");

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

    private UUID devA;
    private UUID devB;
    private UUID outsider;
    private UUID workspaceId;
    private UUID otherWorkspaceId;
    private UUID boardId;
    private UUID foreignBoardId;
    private UUID todoCol;
    private UUID inProgCol;
    private UUID inReviewCol;
    private UUID doneCol;

    @BeforeEach
    void setUp() throws Exception {
        devA = insertUser("dev-a", "Nguyen Van A");
        devB = insertUser("dev-b", "Tran Thi B");
        outsider = insertUser("outsider", "Outsider User");

        workspaceId = insertWorkspace(devA, "Reports WS");
        addMember(workspaceId, devA, "OWNER");
        addMember(workspaceId, devB, "MEMBER");

        otherWorkspaceId = insertWorkspace(outsider, "Other WS");
        addMember(otherWorkspaceId, outsider, "OWNER");

        boardId = createBoard(workspaceId, "Scrum Reports Board", devA);
        todoCol = createColumn(boardId, "To Do", "TODO", devA);
        inProgCol = createColumn(boardId, "In Progress", "IN_PROGRESS", devA);
        inReviewCol = createColumn(boardId, "In Review", "IN_REVIEW", devA);
        doneCol = createColumn(boardId, "Done", "DONE", devA);

        foreignBoardId = createBoard(otherWorkspaceId, "Foreign Board", outsider);
    }

    @Test
    void concurrentSprintStartSerializesUnderBoardLockAndEnforcesSingleActiveSprint() throws Exception {
        UUID sprint1 = createSprint(boardId, "Concurrent Sprint 1", devA);
        UUID sprint2 = createSprint(boardId, "Concurrent Sprint 2", devA);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<MvcResult> f1 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint1)
                                .header("Authorization", bearer(devA)))
                        .andReturn();
            });
            Future<MvcResult> f2 = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/sprints/{sprintId}/start", sprint2)
                                .header("Authorization", bearer(devA)))
                        .andReturn();
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            MvcResult r1 = f1.get(20, TimeUnit.SECONDS);
            MvcResult r2 = f2.get(20, TimeUnit.SECONDS);
            List<MvcResult> results = List.of(r1, r2);

            List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
            assertThat(statuses).containsExactly(200, 409);

            MvcResult rejected = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 409)
                    .findFirst().orElseThrow();
            assertThat(json.readTree(rejected.getResponse().getContentAsString()).path("code").asText())
                    .isEqualTo("ACTIVE_SPRINT_EXISTS");

            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sprints WHERE board_id = ? AND status = 'ACTIVE'", Long.class, boardId))
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void computesExactCycleTimeLeadTimeCfdBurndownAndWorkloadOnDeterministicFixture() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate d8 = today.minusDays(8);
        LocalDate d6 = today.minusDays(6);
        LocalDate d5 = today.minusDays(5);
        LocalDate d4 = today.minusDays(4);
        LocalDate d3 = today.minusDays(3);
        LocalDate d2 = today.minusDays(2);
        LocalDate d1 = today.minusDays(1);
        LocalDate endFuture = today.plusDays(2);

        UUID sprint1 = jdbc.queryForObject("""
                INSERT INTO sprints(board_id, name, goal, status, start_date, end_date, started_at, created_by)
                VALUES (?, 'Sprint 42', 'Deterministic reports', 'ACTIVE', ?, ?, ?, ?) RETURNING id
                """, UUID.class, boardId, d4, endFuture, Timestamp.from(at(d4, 0, 0)), devA);

        UUID foreignSprint = createSprint(foreignBoardId, "Foreign Sprint", outsider);

        // Task 1 (3 pts, DONE, Sprint 1): created D4 08:00 -> IN_PROGRESS D4 10:00 -> DONE D4 16:00 (CT=6h, LT=8h)
        UUID t1 = seedTask(doneCol, "Task 1", 3, devA, sprint1, null, at(d4, 8, 0));
        seedTransition(t1, null, "TODO", at(d4, 8, 0));
        seedTransition(t1, "TODO", "IN_PROGRESS", at(d4, 10, 0));
        seedTransition(t1, "IN_PROGRESS", "DONE", at(d4, 16, 0));

        // Task 2 (2 pts, DONE, Sprint 1): created D4 09:00 -> IN_PROGRESS D3 09:00 -> IN_REVIEW D2 09:00 -> DONE D2 21:00 (CT=36h, LT=60h)
        UUID t2 = seedTask(doneCol, "Task 2", 2, devA, sprint1, null, at(d4, 9, 0));
        seedTransition(t2, null, "TODO", at(d4, 9, 0));
        seedTransition(t2, "TODO", "IN_PROGRESS", at(d3, 9, 0));
        seedTransition(t2, "IN_PROGRESS", "IN_REVIEW", at(d2, 9, 0));
        seedTransition(t2, "IN_REVIEW", "DONE", at(d2, 21, 0));

        // Task 3 (3 pts, DONE, Sprint 1): created D4 12:00 -> IN_PROGRESS D4 14:00 -> DONE D1 14:00 (CT=72h, LT=74h)
        UUID t3 = seedTask(doneCol, "Task 3", 3, devB, sprint1, null, at(d4, 12, 0));
        seedTransition(t3, null, "TODO", at(d4, 12, 0));
        seedTransition(t3, "TODO", "IN_PROGRESS", at(d4, 14, 0));
        seedTransition(t3, "IN_PROGRESS", "DONE", at(d1, 14, 0));

        // Task 4 (null pts, DONE, Sprint 1): created D3 10:00 -> direct DONE D3 12:00 (excluded from CT, LT=2h)
        UUID t4 = seedTask(doneCol, "Task 4 Direct Done", null, devB, sprint1, null, at(d3, 10, 0));
        seedTransition(t4, null, "TODO", at(d3, 10, 0));
        seedTransition(t4, "TODO", "DONE", at(d3, 12, 0));

        // Task 5 (8 pts, IN_PROGRESS, Sprint 1, Dev A, overdue): created D4 08:00 -> IN_PROGRESS D2 10:00
        UUID t5 = seedTask(inProgCol, "Task 5 Overdue", 8, devA, sprint1, at(d1, 12, 0), at(d4, 8, 0));
        seedTransition(t5, null, "TODO", at(d4, 8, 0));
        seedTransition(t5, "TODO", "IN_PROGRESS", at(d2, 10, 0));

        // Task 6 (8 pts, IN_REVIEW, Sprint 1, Dev A, not overdue): created D4 08:00 -> IN_PROGRESS D3 15:00 -> IN_REVIEW D1 10:00
        UUID t6 = seedTask(inReviewCol, "Task 6 Review", 8, devA, sprint1, at(endFuture, 12, 0), at(d4, 8, 0));
        seedTransition(t6, null, "TODO", at(d4, 8, 0));
        seedTransition(t6, "TODO", "IN_PROGRESS", at(d3, 15, 0));
        seedTransition(t6, "IN_PROGRESS", "IN_REVIEW", at(d1, 10, 0));

        // Task 7 (3 pts, TODO, Backlog, Dev B): created before 7-day CFD window (D8 10:00)
        UUID t7 = seedTask(todoCol, "Task 7 Legacy Backlog", 3, devB, null, null, at(d8, 10, 0));
        seedTransition(t7, null, "TODO", at(d8, 10, 0));

        // Task 8 (5 pts, TODO, Backlog, unassigned, overdue): created D2 08:00
        UUID t8 = seedTask(todoCol, "Task 8 Unassigned Overdue", 5, null, null, at(d1, 0, 0), at(d2, 8, 0));
        seedTransition(t8, null, "TODO", at(d2, 8, 0));

        // B3: Archived DONE task in Sprint 1 (13 pts, Dev B, IN_PROGRESS -> DONE) MUST be excluded from ALL 5 reports.
        UUID archivedDone = seedTask(doneCol, "Archived Done Task", 13, devB, sprint1, null, at(d4, 7, 0));
        jdbc.update("UPDATE tasks SET is_archived = TRUE, archived_at = ? WHERE id = ?",
                Timestamp.from(at(d1, 18, 0)), archivedDone);
        seedTransition(archivedDone, null, "TODO", at(d4, 7, 0));
        seedTransition(archivedDone, "TODO", "IN_PROGRESS", at(d4, 9, 0));
        seedTransition(archivedDone, "IN_PROGRESS", "DONE", at(d4, 15, 0));

        // 1. Cycle Time: [6.0, 36.0, 72.0] -> count=3, avg=38.0, median=36.0, p85=61.2
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(3))
                .andExpect(jsonPath("$.averageHours").value(38.0))
                .andExpect(jsonPath("$.medianHours").value(36.0))
                .andExpect(jsonPath("$.p85Hours").value(61.2))
                .andExpect(jsonPath("$.histogram[0].count").value(0))
                .andExpect(jsonPath("$.histogram[1].count").value(1))
                .andExpect(jsonPath("$.histogram[2].count").value(1))
                .andExpect(jsonPath("$.histogram[3].count").value(1))
                .andExpect(jsonPath("$.histogram[4].count").value(0));

        // 2. Lead Time: [2.0, 8.0, 60.0, 74.0] -> count=4, avg=36.0, median=34.0, p85=67.7
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/lead-time", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(4))
                .andExpect(jsonPath("$.averageHours").value(36.0))
                .andExpect(jsonPath("$.medianHours").value(34.0))
                .andExpect(jsonPath("$.p85Hours").value(67.7))
                .andExpect(jsonPath("$.histogram[0].count").value(1))
                .andExpect(jsonPath("$.histogram[1].count").value(1))
                .andExpect(jsonPath("$.histogram[2].count").value(1))
                .andExpect(jsonPath("$.histogram[3].count").value(1))
                .andExpect(jsonPath("$.histogram[4].count").value(0));

        // 3. CFD (7 days: D6..today)
        MvcResult cfdRes = mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cfd", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.series.length()").value(7))
                .andReturn();
        JsonNode cfdSeries = json.readTree(cfdRes.getResponse().getContentAsString()).path("series");
        assertCfdPoint(cfdSeries.get(0), d6, 1, 0, 0, 0);
        assertCfdPoint(cfdSeries.get(1), d5, 1, 0, 0, 0);
        assertCfdPoint(cfdSeries.get(2), d4, 4, 1, 0, 1);
        assertCfdPoint(cfdSeries.get(3), d3, 2, 3, 0, 2);
        assertCfdPoint(cfdSeries.get(4), d2, 2, 3, 0, 3);
        assertCfdPoint(cfdSeries.get(5), d1, 2, 1, 1, 4);
        assertCfdPoint(cfdSeries.get(6), today, 2, 1, 1, 4);

        // 4. Burndown (default selects ACTIVE Sprint 42: D4..today+2, 6 tasks, 24 pts)
        MvcResult burnRes = mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sprintId").value(sprint1.toString()))
                .andExpect(jsonPath("$.sprintName").value("Sprint 42"))
                .andExpect(jsonPath("$.totalTasks").value(6))
                .andExpect(jsonPath("$.completedTasks").value(4))
                .andExpect(jsonPath("$.totalStoryPoints").value(24))
                .andExpect(jsonPath("$.completedStoryPoints").value(8))
                .andExpect(jsonPath("$.series.length()").value(7))
                .andReturn();
        JsonNode burnSeries = json.readTree(burnRes.getResponse().getContentAsString()).path("series");
        assertBurndownPoint(burnSeries.get(0), d4, 24.0, 21, 6.0, 5);
        assertBurndownPoint(burnSeries.get(1), d3, 20.0, 21, 5.0, 4);
        assertBurndownPoint(burnSeries.get(2), d2, 16.0, 19, 4.0, 3);
        assertBurndownPoint(burnSeries.get(3), d1, 12.0, 16, 3.0, 2);
        assertBurndownPoint(burnSeries.get(4), today, 8.0, 16, 2.0, 2);
        assertBurndownPoint(burnSeries.get(5), today.plusDays(1), 4.0, null, 1.0, null);
        assertBurndownPoint(burnSeries.get(6), endFuture, 0.0, null, 0.0, null);

        // 5. Workload (board-wide, default maxTasks=5, maxPoints=13): Dev A overloaded (16 pts), Dev B ok (3 pts)
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxTasksThreshold").value(5))
                .andExpect(jsonPath("$.maxPointsThreshold").value(13))
                .andExpect(jsonPath("$.totalActiveTasks").value(4))
                .andExpect(jsonPath("$.totalActiveStoryPoints").value(24))
                .andExpect(jsonPath("$.unassignedTaskCount").value(1))
                .andExpect(jsonPath("$.unassignedStoryPoints").value(5))
                .andExpect(jsonPath("$.unassignedOverdueCount").value(1))
                .andExpect(jsonPath("$.overloadedMemberCount").value(1))
                .andExpect(jsonPath("$.members.length()").value(2))
                .andExpect(jsonPath("$.members[0].assigneeId").value(devA.toString()))
                .andExpect(jsonPath("$.members[0].assigneeName").value("Nguyen Van A"))
                .andExpect(jsonPath("$.members[0].taskCount").value(2))
                .andExpect(jsonPath("$.members[0].storyPoints").value(16))
                .andExpect(jsonPath("$.members[0].overdueCount").value(1))
                .andExpect(jsonPath("$.members[0].overloaded").value(true))
                .andExpect(jsonPath("$.members[1].assigneeId").value(devB.toString()))
                .andExpect(jsonPath("$.members[1].assigneeName").value("Tran Thi B"))
                .andExpect(jsonPath("$.members[1].taskCount").value(1))
                .andExpect(jsonPath("$.members[1].storyPoints").value(3))
                .andExpect(jsonPath("$.members[1].overloaded").value(false));

        // Sprint-scoped Workload excludes backlog tasks (t7, t8)
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .param("sprintId", sprint1.toString())
                        .param("maxTasks", "1")
                        .param("maxPoints", "20")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActiveTasks").value(2))
                .andExpect(jsonPath("$.unassignedTaskCount").value(0))
                .andExpect(jsonPath("$.members.length()").value(1))
                .andExpect(jsonPath("$.members[0].overloaded").value(true));

        // Validation & anti-IDOR guards
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId)
                        .param("days", "3")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WINDOW_DAYS"));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .param("maxPoints", "0")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WORKLOAD_THRESHOLD"));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .param("sprintId", foreignSprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Verify Micrometer counters recorded for all 5 report endpoints.
        for (String endpoint : List.of("cycle_time", "lead_time", "cfd", "burndown", "workload")) {
            assertThat(metrics.counter("devflow.board.analytics.requests",
                    "endpoint", endpoint, "outcome", "success").count()).isGreaterThanOrEqualTo(1.0);
        }
    }

    @Test
    void handlesEmptyBoardEmptySprintReopenedTasksAndAllNullStoryPointsAcrossAllFiveReports() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate d2 = today.minusDays(2);
        LocalDate d1 = today.minusDays(1);

        // 1. Completely empty board (0 tasks, 0 sprints) -> all 5 reports return 200 with clean empty/zero results.
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(0))
                .andExpect(jsonPath("$.averageHours").value(0.0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/lead-time", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(0))
                .andExpect(jsonPath("$.averageHours").value(0.0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cfd", boardId)
                        .param("days", "7")
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.series.length()").value(7))
                .andExpect(jsonPath("$.series[6].todoCount").value(0))
                .andExpect(jsonPath("$.series[6].doneCount").value(0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sprintId").isEmpty())
                .andExpect(jsonPath("$.series.length()").value(0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActiveTasks").value(0))
                .andExpect(jsonPath("$.totalActiveStoryPoints").value(0))
                .andExpect(jsonPath("$.members.length()").value(0));

        // 2. Empty sprint (0 tasks) -> Burndown & sprint-scoped reports return 200 cleanly.
        UUID emptySprint = jdbc.queryForObject("""
                INSERT INTO sprints(board_id, name, goal, status, start_date, end_date, started_at, created_by)
                VALUES (?, 'Empty Sprint', 'No tasks yet', 'PLANNED', ?, ?, NULL, ?) RETURNING id
                """, UUID.class, boardId, d2, today, devA);

        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .param("sprintId", emptySprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sprintId").value(emptySprint.toString()))
                .andExpect(jsonPath("$.totalTasks").value(0))
                .andExpect(jsonPath("$.totalStoryPoints").value(0))
                .andExpect(jsonPath("$.series.length()").value(3));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .param("sprintId", emptySprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActiveTasks").value(0))
                .andExpect(jsonPath("$.members.length()").value(0));

        // 3. Reopened task (TODO -> IN_PROGRESS -> DONE -> IN_PROGRESS) + all-null storyPoints tasks.
        UUID activeSprint = jdbc.queryForObject("""
                INSERT INTO sprints(board_id, name, goal, status, start_date, end_date, started_at, created_by)
                VALUES (?, 'Null Points Sprint', 'Unestimated', 'ACTIVE', ?, ?, ?, ?) RETURNING id
                """, UUID.class, boardId, d2, today, Timestamp.from(at(d2, 0, 0)), devA);

        UUID reopened = seedTask(inProgCol, "Reopened Task", null, devA, activeSprint, null, at(d2, 8, 0));
        seedTransition(reopened, null, "TODO", at(d2, 8, 0));
        seedTransition(reopened, "TODO", "IN_PROGRESS", at(d2, 10, 0));
        seedTransition(reopened, "IN_PROGRESS", "DONE", at(d1, 10, 0));
        seedTransition(reopened, "DONE", "IN_PROGRESS", at(d1, 16, 0));

        UUID nullPointsTodo = seedTask(todoCol, "Unestimated Todo", null, devA, activeSprint, null, at(d2, 9, 0));
        seedTransition(nullPointsTodo, null, "TODO", at(d2, 9, 0));

        // Reopened task is currently IN_PROGRESS -> excluded from Cycle Time and Lead Time completed counts.
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/cycle-time", boardId)
                        .param("days", "7")
                        .param("sprintId", activeSprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(0))
                .andExpect(jsonPath("$.averageHours").value(0.0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/lead-time", boardId)
                        .param("days", "7")
                        .param("sprintId", activeSprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedCount").value(0))
                .andExpect(jsonPath("$.averageHours").value(0.0));

        // Burndown & Workload handle all-null storyPoints without errors (0 points, exact task counts).
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/burndown", boardId)
                        .param("sprintId", activeSprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTasks").value(2))
                .andExpect(jsonPath("$.completedTasks").value(0))
                .andExpect(jsonPath("$.totalStoryPoints").value(0))
                .andExpect(jsonPath("$.completedStoryPoints").value(0));
        mockMvc.perform(get("/api/v1/boards/{boardId}/reports/workload", boardId)
                        .param("sprintId", activeSprint.toString())
                        .header("Authorization", bearer(devA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActiveTasks").value(2))
                .andExpect(jsonPath("$.totalActiveStoryPoints").value(0))
                .andExpect(jsonPath("$.members[0].assigneeId").value(devA.toString()))
                .andExpect(jsonPath("$.members[0].taskCount").value(2))
                .andExpect(jsonPath("$.members[0].storyPoints").value(0));
    }

    private static Instant at(LocalDate date, int hour, int minute) {
        return date.atTime(hour, minute).toInstant(ZoneOffset.UTC);
    }

    private static void assertCfdPoint(
            JsonNode point, LocalDate date, long todo, long inProg, long inRev, long done) {
        assertThat(point.path("date").asText()).isEqualTo(date.toString());
        assertThat(point.path("todoCount").asLong()).isEqualTo(todo);
        assertThat(point.path("inProgressCount").asLong()).isEqualTo(inProg);
        assertThat(point.path("inReviewCount").asLong()).isEqualTo(inRev);
        assertThat(point.path("doneCount").asLong()).isEqualTo(done);
    }

    private static void assertBurndownPoint(
            JsonNode point, LocalDate date, double idealPts, Integer actualPts, double idealTasks, Integer actualTasks) {
        assertThat(point.path("date").asText()).isEqualTo(date.toString());
        assertThat(point.path("idealRemainingPoints").asDouble()).isEqualTo(idealPts);
        assertThat(point.path("idealRemainingTasks").asDouble()).isEqualTo(idealTasks);
        if (actualPts == null) {
            assertThat(point.path("actualRemainingPoints").isNull()).isTrue();
            assertThat(point.path("actualRemainingTasks").isNull()).isTrue();
        } else {
            assertThat(point.path("actualRemainingPoints").asInt()).isEqualTo(actualPts);
            assertThat(point.path("actualRemainingTasks").asInt()).isEqualTo(actualTasks);
        }
    }

    private UUID seedTask(
            UUID colId, String title, Integer points, UUID assigneeId, UUID sprintId, Instant dueDate, Instant createdAt) {
        return jdbc.queryForObject("""
                INSERT INTO tasks(column_id, title, position, priority, issue_type, story_points, assignee_id,
                                  sprint_id, due_date, created_at, updated_at)
                VALUES (?, ?, 0, 'MEDIUM', 'TASK', ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, colId, title, points, assigneeId, sprintId,
                dueDate == null ? null : Timestamp.from(dueDate),
                Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void seedTransition(UUID taskId, String fromCat, String toCat, Instant occurredAt) {
        jdbc.update("""
                INSERT INTO task_status_transitions(board_id, task_id, from_category, to_category, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """, boardId, taskId, fromCat, toCat, Timestamp.from(occurredAt));
    }

    private UUID insertUser(String prefix, String fullName) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'hash', ?, 'ACTIVE')",
                id, prefix + "-" + id + "@devflow.test", fullName);
        return id;
    }

    private UUID insertWorkspace(UUID ownerId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, ownerId);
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

    private UUID createSprint(UUID bId, String name, UUID actor) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/boards/{boardId}/sprints", bId)
                        .header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("id").asText());
    }
}
