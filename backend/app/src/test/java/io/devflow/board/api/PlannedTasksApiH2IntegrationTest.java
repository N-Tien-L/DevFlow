package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class PlannedTasksApiH2IntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private MeterRegistry meters;

    private UUID workspace;
    private UUID member;
    private UUID board;
    private UUID column;

    @BeforeEach
    void setUp() {
        member = insertUser();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Plan WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspace, "plan-" + workspace, member);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, member);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Plan Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, column, board);
    }

    @Test
    void aPlanIsCountedOnceAndImpossibleCountsAreRefused() throws Exception {
        String auth = bearer(member);
        double createdBefore = metric("created");
        double editedBefore = metric("edited");
        double droppedBefore = metric("dropped");
        UUID planId = UUID.randomUUID();
        Map<String, Object> plan = plan(planId, 3, 1, "One", "Two");

        mvc.perform(post("/api/v1/boards/{boardId}/planned-tasks", board)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(plan)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.tasks.length()").value(2));

        assertThat(metric("created") - createdBefore).isEqualTo(2.0);
        assertThat(metric("edited") - editedBefore).isEqualTo(1.0);
        assertThat(metric("dropped") - droppedBefore).isEqualTo(1.0);
        long tasksAfterFirst = taskCount();

        mvc.perform(post("/api/v1/boards/{boardId}/planned-tasks", board)
                        .header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(plan(planId, 2, 2, "One", "Two"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true));

        assertThat(metric("created") - createdBefore).isEqualTo(2.0);
        assertThat(metric("edited") - editedBefore).isEqualTo(1.0);
        assertThat(metric("dropped") - droppedBefore).isEqualTo(1.0);
        assertThat(taskCount()).isEqualTo(tasksAfterFirst);

        for (Map<String, Object> invalid : List.of(plan(UUID.randomUUID(), 7, 0, "Too many"),
                plan(UUID.randomUUID(), 0, -1, "Too few"))) {
            mvc.perform(post("/api/v1/boards/{boardId}/planned-tasks", board)
                            .header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(invalid)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }

        assertThat(taskCount()).isEqualTo(tasksAfterFirst);
        assertThat(metric("created") - createdBefore).isEqualTo(2.0);
        assertThat(metric("edited") - editedBefore).isEqualTo(1.0);
        assertThat(metric("dropped") - droppedBefore).isEqualTo(1.0);
    }

    private Map<String, Object> plan(UUID planId, int proposed, int edited, String... titles) {
        var body = new LinkedHashMap<String, Object>();
        body.put("planId", planId);
        body.put("columnId", column);
        body.put("proposed", proposed);
        body.put("edited", edited);
        body.put("tasks", java.util.Arrays.stream(titles).map(title -> Map.<String, Object>of("title", title)).toList());
        return body;
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', 'Test User', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "plan-" + id + "@devflow.test");
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "plan-" + userId + "@devflow.test");
    }

    private long taskCount() {
        return jdbc.queryForObject("SELECT count(*) FROM tasks WHERE column_id = ?", Long.class, column);
    }

    private double metric(String result) {
        var counter = meters.find("devflow.board.planned_tasks").tag("result", result).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
