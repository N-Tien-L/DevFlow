package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** What became of an AI answer, through the real application on PostgreSQL 17 with Flyway. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.ai.outcomes.enabled=true"
})
@AutoConfigureMockMvc
class AnswerOutcomeApiIntegrationTest extends SharedPostgresDatabase {

    private static final String REPORT = "/api/v1/ai/workspaces/{workspaceId}/answers/{answerId}/outcome";
    private static final Database POSTGRES = newDevflowDatabase();

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private RateLimiterService rateLimits;
    @Autowired private MeterRegistry meters;
    @Autowired private AnswerOutcomes outcomes;

    private UUID member;
    private UUID outsider;
    private UUID workspace;
    private UUID foreignWorkspace;
    private UUID task;

    @BeforeEach
    void setUp() {
        rateLimits.clearAll();
        jdbc.update("DELETE FROM ai_answer_outcomes");
        member = user();
        outsider = user();
        workspace = workspace(member);
        foreignWorkspace = workspace(outsider);
        task = task(workspace);
    }

    @Test
    void bothAnswersCarryAnIdAndARowWithoutContentOrPeople() throws Exception {
        summarizedFailure();
        UUID fix = answer("suggested-fix");
        UUID checklist = answer("checklist");

        assertThat(fix).isNotEqualTo(checklist);
        for (var expected : Map.of(fix, "suggested_fix", checklist, "ai_checklist").entrySet()) {
            var row = jdbc.queryForMap("SELECT * FROM ai_answer_outcomes WHERE id = ?", expected.getKey());
            assertThat(row).containsOnlyKeys("id", "workspace_id", "feature", "model", "outcome", "shown_at",
                    "reported_at");
            assertThat(row).containsEntry("workspace_id", workspace).containsEntry("feature", expected.getValue())
                    .containsEntry("outcome", "SHOWN").containsEntry("reported_at", null);
            assertThat((String) row.get("model")).isNotBlank();
            assertThat(row.toString()).doesNotContain(member.toString(), task.toString());
        }
    }

    @Test
    void aRefusedRequestLeavesNoRow() throws Exception {
        ask("suggested-fix", member).andExpect(status().isNotFound());
        ask("checklist", outsider).andExpect(status().isForbidden());

        assertThat(rows()).isZero();
    }

    @Test
    void aFailedInsertKeepsTheAnswerAndCountsTheLoss() throws Exception {
        double lost = count("lost");
        jdbc.execute("ALTER TABLE ai_answer_outcomes RENAME TO ai_answer_outcomes_away");
        try {
            var body = json.readTree(ask("checklist", member).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            assertThat(body.path("items")).isNotEmpty();
            assertThat(body.has("answerId")).isFalse();
            report(member, workspace, UUID.randomUUID(), "ACCEPTED").andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("AI_OUTCOME_UNAVAILABLE"));
        } finally {
            jdbc.execute("ALTER TABLE ai_answer_outcomes_away RENAME TO ai_answer_outcomes");
        }
        assertThat(count("lost")).isEqualTo(lost + 1);
    }

    /** The answer may come back from the provider after the workspace is gone. */
    @Test
    void anAnswerForADeletedWorkspaceLeavesNoRow() {
        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, foreignWorkspace, "stub")).isNotNull();
        jdbc.update("DELETE FROM ai_answer_outcomes");
        assertThat(jdbc.update("DELETE FROM workspaces WHERE id = ?", foreignWorkspace)).isOne();

        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, foreignWorkspace, "stub")).isNull();

        assertThat(rows()).isZero();
    }

    @Test
    void theLatestReportCountsAndARepeatedOneChangesNothing() throws Exception {
        UUID answer = answer("checklist");

        report(member, workspace, answer, "ACCEPTED").andExpect(status().isNoContent());
        var first = jdbc.queryForMap("SELECT * FROM ai_answer_outcomes WHERE id = ?", answer);
        report(member, workspace, answer, "ACCEPTED").andExpect(status().isNoContent());

        assertThat(first).containsEntry("outcome", "ACCEPTED");
        assertThat(first.get("reported_at")).isNotNull();
        assertThat(jdbc.queryForMap("SELECT * FROM ai_answer_outcomes WHERE id = ?", answer)).isEqualTo(first);
        for (String next : new String[] {"CHANGED", "REJECTED"}) {
            report(member, workspace, answer, next).andExpect(status().isNoContent());
            assertThat(outcome(answer)).isEqualTo(next);
        }
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void anUnknownValueIsRefusedAndTheRecordStays() throws Exception {
        UUID answer = answer("checklist");

        for (String body : new String[] {"{\"outcome\":\"SHOWN\"}", "{\"outcome\":\"accepted\"}", "{\"outcome\":\"\"}",
                "{\"outcome\":null}", "{}", ""}) {
            send(member, workspace, answer, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("AI_OUTCOME_INVALID"));
        }
        send(member, workspace, answer, "{not json").andExpect(status().isBadRequest());
        assertThat(outcome(answer)).isEqualTo("SHOWN");
    }

    @Test
    void onlyAMemberReportsAndOnlyOnAnAnswerOfThatWorkspace() throws Exception {
        UUID answer = answer("checklist");

        report(null, workspace, answer, "REJECTED").andExpect(status().isUnauthorized());
        report(outsider, workspace, answer, "REJECTED").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        report(outsider, foreignWorkspace, answer, "REJECTED").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_ANSWER_NOT_FOUND"));
        report(member, workspace, UUID.randomUUID(), "REJECTED").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_ANSWER_NOT_FOUND"));
        assertThat(outcome(answer)).isEqualTo("SHOWN");

        jdbc.update("UPDATE ai_answer_outcomes SET shown_at = now() - interval '91 days'");
        report(member, workspace, answer, "REJECTED").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_ANSWER_NOT_FOUND"));
    }

    @Test
    void reportsHaveTheirOwnLimitAndSpendNoAiQuota() throws Exception {
        UUID answer = answer("checklist");
        for (int sent = 0; sent < 30; sent++) {
            report(member, workspace, answer, "ACCEPTED").andExpect(status().isNoContent());
        }

        report(member, workspace, answer, "ACCEPTED").andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));
        // The quota of AI requests is far smaller than 30, so a shared one would be empty.
        ask("checklist", member).andExpect(status().isOk());
    }

    private UUID answer(String feature) throws Exception {
        JsonNode body = json.readTree(ask(feature, member).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        return UUID.fromString(body.path("answerId").asText());
    }

    private ResultActions ask(String feature, UUID actor) throws Exception {
        return mockMvc.perform(post("/api/v1/ai/tasks/{taskId}/" + feature, task)
                .header(HttpHeaders.AUTHORIZATION, bearer(actor)));
    }

    private ResultActions report(UUID actor, UUID workspaceId, UUID answer, String outcome) throws Exception {
        return send(actor, workspaceId, answer, json.writeValueAsString(Map.of("outcome", outcome)));
    }

    private ResultActions send(UUID actor, UUID workspaceId, UUID answer, String body) throws Exception {
        var request = put(REPORT, workspaceId, answer).contentType(MediaType.APPLICATION_JSON).content(body);
        if (actor != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(actor));
        }
        return mockMvc.perform(request);
    }

    private String bearer(UUID actor) {
        return "Bearer " + tokens.generateAccessToken(actor, actor + "@devflow.test");
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM ai_answer_outcomes", Integer.class);
    }

    private String outcome(UUID answer) {
        return jdbc.queryForObject("SELECT outcome FROM ai_answer_outcomes WHERE id = ?", String.class, answer);
    }

    private double count(String outcome) {
        return meters.find("devflow.ai.answer_outcomes").tag("outcome", outcome).counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at) "
                + "VALUES (?, ?, 'test-hash', 'Test person', 'ACTIVE', now())", id, id + "@devflow.test");
        return id;
    }

    private UUID workspace(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, 'Outcomes', ?, ?)", id, "ws-" + id,
                owner);
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, 'OWNER')",
                UUID.randomUUID(), id, owner);
        return id;
    }

    private UUID task(UUID workspaceId) {
        UUID board = UUID.randomUUID();
        UUID column = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Board')", board, workspaceId);
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, 'To do', 0, 'TODO')",
                column, board);
        jdbc.update("INSERT INTO tasks(id, column_id, title, position) VALUES (?, ?, 'Checkout fails', 0)", id, column);
        return id;
    }

    private void summarizedFailure() {
        UUID repository = UUID.randomUUID();
        UUID pipeline = UUID.randomUUID();
        UUID failure = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url,
                    webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', ?, 'org/api', 'https://github.com/devflow-test/api', 'test:outcomes')
                """, repository, workspace, repository.toString());
        jdbc.update("""
                INSERT INTO ci_pipelines(id, repository_id, pipeline_id, run_attempt, commit_sha, branch, status,
                    provider_status, provider_conclusion, started_at, finished_at)
                VALUES (?, ?, '9101', 1, ?, 'main', 'FAILED', 'completed', 'failure', now(), now())
                """, pipeline, repository, "a".repeat(40));
        jdbc.update("""
                INSERT INTO ci_failures(id, pipeline_id, failure_key, stage_name, job_name, log_status, raw_log_snippet,
                    raw_log_reference, log_bytes, log_digest, log_event_id, log_ready_at, log_expires_at)
                VALUES (?, ?, 'workflow-run', 'workflow', 'aggregate', 'READY', 'log', ?, 3, ?, ?, clock_timestamp(),
                    clock_timestamp() + interval '1 hour')
                """, failure, pipeline, "ci-log:" + failure, "a".repeat(64), UUID.randomUUID());
        jdbc.update("INSERT INTO ci_failed_task_links(pipeline_id, task_id) VALUES (?, ?)", pipeline, task);
        jdbc.update("""
                INSERT INTO ai_ci_summaries(pipeline_id, workspace_id, provider_run_id, run_attempt, repo, commit_sha,
                    summary_markdown, source)
                VALUES (?, ?, '9101', 1, 'org/api', ?, '- Checkout timed out', 'LLM')
                """, pipeline.toString(), workspace, "a".repeat(40));
    }
}
