package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "devflow.board.discovery.rate-limit.capacity=2",
        "devflow.board.discovery.rate-limit.refill-seconds=60"
})
@AutoConfigureMockMvc
class WorkspaceTaskDiscoveryThrottleH2IntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private UUID workspace;
    private UUID member;

    @BeforeEach
    void fixture() {
        UUID owner = insertUser();
        member = insertUser();
        workspace = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id,name,slug,owner_id,created_at,updated_at)
                VALUES (?,'Throttle workspace',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, workspace, "throttle-" + workspace, owner);
        jdbc.update("""
                INSERT INTO workspace_members(id,workspace_id,user_id,role,created_at,updated_at)
                VALUES (?,?,?,'MEMBER',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, member);
    }

    @Test
    void budgetsSearchesAndMyTasksIndependentlyWithRetryAfter() throws Exception {
        String actor = bearer(member);
        String search = "/api/v1/workspaces/" + workspace + "/tasks/search";
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle"))
                .andExpect(status().isOk());
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle"))
                .andExpect(status().isOk());
        mvc.perform(get(search).header("Authorization", actor).param("q", "needle"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        String myTasks = "/api/v1/tasks/me";
        mvc.perform(get(myTasks).header("Authorization", actor)).andExpect(status().isOk());
        mvc.perform(get(myTasks).header("Authorization", actor)).andExpect(status().isOk());
        mvc.perform(get(myTasks).header("Authorization", actor))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        assertThat(meters.find("devflow.board.discovery.throttled")
                .tags("endpoint", "search", "throttled", "rate_limited").counter().count()).isEqualTo(1);
        assertThat(meters.find("devflow.board.discovery.throttled")
                .tags("endpoint", "my-tasks", "throttled", "rate_limited").counter().count()).isEqualTo(1);
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,email,password_hash,full_name,status,created_at,updated_at)
                VALUES (?,?,'test-hash','Throttle fixture','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test");
        return id;
    }

    private String bearer(UUID user) {
        return "Bearer " + tokens.generateAccessToken(user, user + "@devflow.test");
    }
}
