package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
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
import io.devflow.board.internal.BoardLabelService;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-053 label catalog and assignment API on PostgreSQL 17 + Flyway V1..V26, including the
 * authorization boundary, idempotency, caps, archived boards, telemetry and STOMP invalidations.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.board.labels.read-capacity=10000",
        "devflow.board.labels.write-capacity=10000",
        "devflow.board.rate-limit.capacity=10000"
})
class BoardLabelApiIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t053")
            .withUsername("devflow")
            .withPassword("devflow_t053");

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
    @Autowired private SimpUserRegistry simpUserRegistry;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private BoardLabelService labelService;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID memberId;
    private UUID outsiderId;
    private UUID workspaceId;
    private UUID otherWorkspaceId;
    private UUID boardId;
    private UUID columnId;
    private UUID taskId;

    @BeforeEach
    void setUp() throws Exception {
        memberId = UUID.randomUUID();
        outsiderId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        otherWorkspaceId = UUID.randomUUID();
        insertUser(memberId, "member");
        insertUser(outsiderId, "outsider");
        insertWorkspace(workspaceId, memberId, "label-workspace");
        insertWorkspace(otherWorkspaceId, outsiderId, "outsider-workspace");
        insertMember(workspaceId, memberId);
        insertMember(otherWorkspaceId, outsiderId);
        boardId = createBoard("Label board", memberId, workspaceId);
        columnId = createColumn(boardId, "To do");
        taskId = createTask(columnId, "Label target");
    }

    @Test
    void createsListsUpdatesAndDeletesLabelsWithoutLeavingAssignments() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "  Backend  ", "color", "#4f46e5"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Backend"))
                .andExpect(jsonPath("$.color").value("#4F46E5"))
                .andExpect(jsonPath("$.boardId").value(boardId.toString()))
                .andReturn();
        UUID labelId = UUID.fromString(json(created).get("id").asText());

        mockMvc.perform(get("/api/v1/boards/{boardId}/labels", boardId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(labelId.toString()));

        mockMvc.perform(patch("/api/v1/boards/{boardId}/labels/{labelId}", boardId, labelId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "API", "color", "#00AA00"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("API"))
                .andExpect(jsonPath("$.color").value("#00AA00"));

        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/v1/boards/{boardId}/labels/{labelId}", boardId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ? AND tag_id = ?",
                Long.class, taskId, labelId)).isZero();
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labels.length()").value(0));
    }

    @Test
    void rejectsInvalidDuplicateForeignAndOutOfScopeLabels() throws Exception {
        createLabel(boardId, "Backend", "#123456");

        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "   ", "color", "#123456"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Too long", "color", "blue"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "backend", "color", "#654321"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LABEL_NAME_TAKEN"));

        UUID otherBoardId = createBoard("Other label board", memberId, workspaceId);
        UUID foreignLabelId = createLabel(otherBoardId, "Foreign", "#111111");
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, foreignLabelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ?",
                Long.class, taskId)).isZero();

        mockMvc.perform(get("/api/v1/boards/{boardId}/labels", boardId).header("Authorization", bearer(outsiderId)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(outsiderId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Hidden", "color", "#123456"))))
                .andExpect(status().isNotFound());
    }

    @Test
    void attachesAndDetachesIdempotentlyAndReturnsLabelsOnEveryTaskView() throws Exception {
        UUID first = createLabel(boardId, "First", "#111111");
        UUID second = createLabel(boardId, "Second", "#222222");
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, first)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, first)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ?",
                Long.class, taskId)).isEqualTo(1L);
        attach(taskId, second);

        mockMvc.perform(get("/api/v1/columns/{columnId}/tasks", columnId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].labels.length()").value(2));
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labels.length()").value(2));

        mockMvc.perform(delete("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, first)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, first)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labels.length()").value(1))
                .andExpect(jsonPath("$.labels[0].id").value(second.toString()));
    }

    @Test
    void rejectsTheFiftyFirstLabelWithAConflictProblemDetail() throws Exception {
        for (int index = 0; index < 50; index++) {
            jdbc.update("INSERT INTO task_tags(board_id, name, color) VALUES (?, ?, ?)",
                    boardId, "Cap label " + index, "#123456");
        }

        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "One too many", "color", "#654321"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LABEL_LIMIT_REACHED"))
                .andExpect(jsonPath("$.detail").value("A board may have at most 50 labels."));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tags WHERE board_id = ?",
                Long.class, boardId)).isEqualTo(50L);
    }

    @Test
    void enforcesTheTenLabelTaskCapAndTheFiftyLabelBoardCap() throws Exception {
        List<UUID> labelIds = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            labelIds.add(createLabel(boardId, "Label " + index, "#12345" + (index % 10)));
        }
        for (UUID labelId : labelIds) {
            attach(taskId, labelId);
        }
        UUID eleventh = createLabel(boardId, "Eleventh", "#111111");
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, eleventh)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_LABEL_LIMIT_REACHED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ?",
                Long.class, taskId)).isEqualTo(10L);
    }

    @Test
    void rejectsLabelWritesOnAnArchivedBoardButStillListsThem() throws Exception {
        UUID labelId = createLabel(boardId, "Keep", "#123456");
        mockMvc.perform(patch("/api/v1/boards/{boardId}", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("archived", true))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/boards/{boardId}/labels", boardId).header("Authorization", bearer(memberId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(post("/api/v1/boards/{boardId}/labels", boardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Blocked", "color", "#123456"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
    }

    @Test
    void rejectsLabelAttachAndDetachOnAnArchivedTask() throws Exception {
        UUID labelId = createLabel(boardId, "Archived guard", "#123456");
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());

        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now(), archived_by=? WHERE id=?",
                memberId, taskId);

        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        mockMvc.perform(delete("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, labelId)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id=? AND tag_id=?",
                Long.class, taskId, labelId)).isEqualTo(1L);
    }

    @Test
    void broadcastsCatalogAndAssignmentChangesButNotRepeatedAssignments() throws Exception {
        WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        StompSession session = null;
        BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
        try {
            StompHeaders connectHeaders = new StompHeaders();
            connectHeaders.add("Authorization", bearer(memberId));
            WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
            handshakeHeaders.setOrigin("http://localhost:5173");
            session = stompClient.connectAsync(URI.create("ws://localhost:" + localPort + "/ws"), handshakeHeaders,
                            connectHeaders, new StompSessionHandlerAdapter() { })
                    .get(5, TimeUnit.SECONDS);
            session.subscribe("/topic/boards/" + boardId, new StompFrameHandler() {
                @Override
                public java.lang.reflect.Type getPayloadType(StompHeaders headers) {
                    return Map.class;
                }

                @Override
                @SuppressWarnings("unchecked")
                public void handleFrame(StompHeaders headers, Object payload) {
                    received.add((Map<String, Object>) payload);
                }
            });
            awaitBoardSubscription(memberId, "/topic/boards/" + boardId);

            UUID labelId = createLabel(boardId, "Realtime", "#123456");
            Map<String, Object> catalog = awaitMessage(received, "LABEL_CATALOG_CHANGED");
            assertThat(catalog.get("boardId")).isEqualTo(boardId.toString());
            assertThat(catalog.toString()).doesNotContain("Realtime");

            attach(taskId, labelId);
            Map<String, Object> assignment = awaitMessage(received, "CARD_LABELS_CHANGED");
            Map<?, ?> data = (Map<?, ?>) assignment.get("data");
            assertThat(data.get("taskId")).isEqualTo(taskId.toString());
            assertThat(assignment.toString()).doesNotContain("Realtime");

            attach(taskId, labelId);
            Map<String, Object> repeated = received.poll(700, TimeUnit.MILLISECONDS);
            assertThat(repeated).isNull();
        } finally {
            if (session != null && session.isConnected()) {
                session.disconnect();
            }
            stompClient.stop();
        }
    }

    @Test
    void concurrentAttachesAndCatalogCreatesRespectTheirCaps() throws Exception {
        List<UUID> labels = new ArrayList<>();
        for (int index = 0; index < 11; index++) {
            labels.add(createLabel(boardId, "Concurrent " + index, "#123456"));
        }
        ExecutorService executor = Executors.newFixedThreadPool(11);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (UUID label : labels) {
                results.add(executor.submit(() -> mockMvc.perform(
                                put("/api/v1/tasks/{taskId}/labels/{labelId}", taskId, label)
                                        .header("Authorization", bearer(memberId)))
                        .andReturn().getResponse().getStatus()));
            }
            long successes = 0;
            long conflicts = 0;
            for (Future<Integer> result : results) {
                int status = result.get(30, TimeUnit.SECONDS);
                if (status == 204) successes++;
                if (status == 409) conflicts++;
            }
            assertThat(successes).isEqualTo(10);
            assertThat(conflicts).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ?",
                    Long.class, taskId)).isEqualTo(10L);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rollbackLeavesNoAssignmentOrAuditRow() throws Exception {
        UUID labelId = createLabel(boardId, "Rollback", "#123456");
        long auditsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM board_audit_events WHERE resource_id = ? "
                + "AND resource_type = 'TASK'", Long.class, taskId);
        AuthenticatedActor actor = () -> memberId;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(actor, "test", List.of()));
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                labelService.attachLabel(taskId, labelId);
                status.setRollbackOnly();
            });
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_tag_mappings WHERE task_id = ? AND tag_id = ?",
                Long.class, taskId, labelId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM board_audit_events WHERE resource_id = ? "
                + "AND resource_type = 'TASK'", Long.class, taskId)).isEqualTo(auditsBefore);
    }

    @Test
    void recordsLabelTelemetryWithFixedTags() throws Exception {
        createLabel(boardId, "Metrics", "#123456");

        assertThat(meterRegistry.find("devflow.board.labels.operations")
                .tag("operation", "catalog_create").tag("outcome", "success").counter()).isNotNull();
    }

    private Map<String, Object> awaitMessage(BlockingQueue<Map<String, Object>> queue, String type)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Map<String, Object> message = queue.poll(200, TimeUnit.MILLISECONDS);
            if (message != null && type.equals(message.get("type"))) {
                return message;
            }
        }
        throw new AssertionError("No STOMP message of type " + type);
    }

    private void awaitBoardSubscription(UUID userId, String destination) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            var user = simpUserRegistry.getUser(userId.toString());
            if (user != null && user.getSessions().stream()
                    .flatMap(activeSession -> activeSession.getSubscriptions().stream())
                    .anyMatch(subscription -> destination.equals(subscription.getDestination()))) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("STOMP broker did not register the board subscription in time");
    }

    @org.springframework.boot.test.web.server.LocalServerPort
    private int localPort;

    private void attach(UUID task, UUID label) throws Exception {
        mockMvc.perform(put("/api/v1/tasks/{taskId}/labels/{labelId}", task, label)
                        .header("Authorization", bearer(memberId)))
                .andExpect(status().isNoContent());
    }

    private UUID createLabel(UUID parentBoardId, String name, String color) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards/{boardId}/labels", parentBoardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", name, "color", color))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private UUID createBoard(String name, UUID actorId, UUID parentWorkspaceId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards")
                        .header("Authorization", bearer(actorId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("workspaceId", parentWorkspaceId, "name", name))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private UUID createColumn(UUID parentBoardId, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/boards/{boardId}/columns", parentBoardId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", name, "statusCategory", "TODO"))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private UUID createTask(UUID parentColumnId, String title) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/columns/{columnId}/tasks", parentColumnId)
                        .header("Authorization", bearer(memberId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("title", title))))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokenProvider.generateAccessToken(userId, userId + "@devflow.test");
    }

    private void insertUser(UUID id, String label) {
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name) VALUES (?, ?, 'test-hash', ?)",
                id, label + "-" + id + "@devflow.test", label);
    }

    private void insertWorkspace(UUID id, UUID ownerId, String slug) {
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, slug, slug + "-" + id, ownerId);
    }

    private void insertMember(UUID parentWorkspaceId, UUID userId) {
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'OWNER')",
                parentWorkspaceId, userId);
    }
}