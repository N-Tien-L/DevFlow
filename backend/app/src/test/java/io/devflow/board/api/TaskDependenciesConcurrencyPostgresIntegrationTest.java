package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-066 PostgreSQL 17 + Flyway concurrency test verifying that two simultaneous reverse-edge
 * link creations serialize under the Board row lock so exactly one succeeds and the other fails
 * with 422 TASK_DEPENDENCY_CYCLE.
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
        "devflow.board.rate-limit.capacity=10000"
})
class TaskDependenciesConcurrencyPostgresIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t066_conc")
            .withUsername("devflow")
            .withPassword("devflow_t066");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider tokenProvider;
    @MockitoSpyBean private BoardRealtimeBroadcaster broadcaster;

    private UUID memberId;
    private UUID workspaceId;
    private UUID boardId;
    private UUID columnId;
    private UUID taskA;
    private UUID taskB;

    @BeforeEach
    void setUp() throws Exception {
        memberId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name) VALUES (?, ?, 'test-hash', 'Conc Member')",
                memberId, "conc-" + memberId + "@devflow.test");
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, 'Conc WS', ?, ?)",
                workspaceId, "conc-" + workspaceId, memberId);
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'OWNER')",
                workspaceId, memberId);

        boardId = createBoard("Concurrency Board");
        columnId = createColumn(boardId, "To Do");
        taskA = createTask(columnId, "Task A");
        taskB = createTask(columnId, "Task B");
    }

    @Test
    void concurrentReverseLinksSerializeUnderBoardLockAndNeverCreateACycle() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<MvcResult> forward = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                                .header("Authorization", bearer(memberId))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(
                                        Map.of("direction", "BLOCKS", "targetTaskId", taskB))))
                        .andReturn();
            });
            Future<MvcResult> reverse = pool.submit(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskB)
                                .header("Authorization", bearer(memberId))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(
                                        Map.of("direction", "BLOCKS", "targetTaskId", taskA))))
                        .andReturn();
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            MvcResult r1 = forward.get(20, TimeUnit.SECONDS);
            MvcResult r2 = reverse.get(20, TimeUnit.SECONDS);
            List<MvcResult> results = List.of(r1, r2);

            List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
            assertThat(statuses).containsExactly(201, 422);

            MvcResult rejected = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 422).findFirst().orElseThrow();
            assertThat(objectMapper.readTree(rejected.getResponse().getContentAsString()).get("code").asText())
                    .isEqualTo("TASK_DEPENDENCY_CYCLE");

            MvcResult created = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 201).findFirst().orElseThrow();
            UUID linkId = UUID.fromString(
                    objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_links WHERE board_id = ?", Long.class, boardId))
                    .isEqualTo(1L);

            // Deleting the winning link works cleanly against real PostgreSQL audit constraints too.
            mockMvc.perform(delete("/api/v1/tasks/{taskId}/links/{linkId}", taskA, linkId)
                            .header("Authorization", bearer(memberId)))
                    .andExpect(status().isNoContent());
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM board_audit_events WHERE workspace_id = ? AND action IN ('LINK_CREATED', 'LINK_DELETED')",
                    Long.class, workspaceId)).isEqualTo(2L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void deletingBlockerTaskCascadesLinksUnblocksDependentAndBroadcastsDependentColumn() throws Exception {
        UUID dependentCol = createColumn(boardId, "In Progress");
        UUID dependent = createTask(dependentCol, "Blocked Card");
        mockMvc.perform(post("/api/v1/tasks/{taskId}/links", taskA)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("direction", "BLOCKS", "targetTaskId", dependent))))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true))
                .andExpect(jsonPath("$.blockedByCount").value(1));

        clearInvocations(broadcaster);
        mockMvc.perform(delete("/api/v1/tasks/{taskId}", taskA).header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", dependent).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false))
                .andExpect(jsonPath("$.blockedByCount").value(0));

        ArgumentCaptor<BoardMutationMessage> captor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(broadcaster).broadcast(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(BoardMutationType.CARD_DELETED);
        assertThat(captor.getValue().data().affectedColumnIds()).containsExactlyInAnyOrder(columnId, dependentCol);
    }

    private UUID createBoard(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("workspaceId", workspaceId, "name", name))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createColumn(UUID targetBoardId, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards/{boardId}/columns", targetBoardId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "statusCategory", "TODO"))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createTask(UUID targetColumnId, String title) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", targetColumnId)
                        .header("Authorization", bearer(memberId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", title))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokenProvider.generateAccessToken(userId, userId + "@devflow.test");
    }
}
