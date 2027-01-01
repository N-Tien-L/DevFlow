package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The Git facts of one task, as the AI features read them: AI only, one workspace, one task. */
class AiTaskGitReadsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID OLDER = UUID.randomUUID();
    private static final UUID NEWER = UUID.randomUUID();
    private static final UUID FAILURE = UUID.randomUUID();
    private static HttpServer server;
    private static String origin;
    private static java.util.function.Function<String[], String> withoutEvidence;
    private static JdbcTemplate database;

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(data, "classpath:db/migration").migrate();

        UUID repository = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories (id, workspace_id, provider, remote_repo_id, name, repository_url,
                        webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', '7', 'acme/shop', 'https://github.com/acme/shop', 'ref')
                """, repository, WORKSPACE);
        for (var run : List.of(new Object[] {OLDER, "900", 1, "2026-12-01T10:00:00Z"},
                new Object[] {NEWER, "901", 2, "2026-12-02T10:00:00Z"})) {
            jdbc.update("""
                    INSERT INTO ci_pipelines (id, repository_id, pipeline_id, run_attempt, commit_sha, status,
                            finished_at)
                    VALUES (?, ?, ?, ?, ?, 'FAILED', ?::timestamptz)
                    """, run[0], repository, run[1], run[2], "a".repeat(40), run[3]);
            jdbc.update("INSERT INTO ci_failed_task_links (pipeline_id, task_id) VALUES (?, ?)", run[0], TASK);
        }
        jdbc.update("""
                INSERT INTO ci_failures (id, pipeline_id, failure_key, stage_name, job_name, log_status,
                        log_error_code)
                VALUES (?, ?, 'workflow-run', 'build', 'test', 'FAILED', 'NOT_FOUND')
                """, FAILURE, NEWER);

        UUID commit = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO git_commits (id, repository_id, sha, message, committed_at)
                VALUES (?, ?, ?, 'T-1 fix the acme cart', '2026-12-01T09:00:00Z')
                """, commit, repository, "a".repeat(40));
        jdbc.update("INSERT INTO git_commit_task_links (commit_id, task_id, source_kind) VALUES (?, ?, 'MESSAGE')",
                commit, TASK);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(server, "gitci", KEY, GitCiRuntime.privateReads(data, true));
        withoutEvidence = GitCiRuntime.privateReads(data, false);
        database = jdbc;
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        POSTGRES.stop();
    }

    @Test
    void theNewestFailedAttemptOfTheTaskComesWithItsLogState() throws Exception {
        var attempt = JSON.readTree(read("task-attempt/" + WORKSPACE + "/" + TASK));

        assertEquals(NEWER.toString(), attempt.path("pipelineId").asText());
        assertEquals("901", attempt.path("providerRunId").asText());
        assertEquals(2, attempt.path("runAttempt").asInt());
        assertEquals(FAILURE.toString(), attempt.path("failureId").asText());
        assertEquals("FAILED", attempt.path("logStatus").asText());
        assertEquals("acme/shop", attempt.path("repoName").asText());
        assertEquals("2026-12-02T10:00:00Z", attempt.path("occurredAt").asText());
    }

    @Test
    void aNamedAttemptMayBeGivenByItsIdOrItsProviderRun() throws Exception {
        for (String pipelineId : List.of(OLDER.toString(), "900")) {
            var attempt = JSON.readTree(read("linked-attempt/" + WORKSPACE + "/" + TASK + "/" + encoded(pipelineId)));
            assertEquals(OLDER.toString(), attempt.path("pipelineId").asText(), pipelineId);
        }
        for (String unknown : List.of("902", "' OR 1=1 --", "../../etc", "x".repeat(255))) {
            assertEquals("null", read("linked-attempt/" + WORKSPACE + "/" + TASK + "/" + encoded(unknown)), unknown);
        }
    }

    @Test
    void theSummaryListsThatOneTask() throws Exception {
        var summaries = JSON.readTree(read("task-git/" + WORKSPACE + "/" + TASK));

        assertEquals(WORKSPACE.toString(), summaries.path("workspaceId").asText());
        assertEquals(1, summaries.path("items").size());
        assertEquals(TASK.toString(), summaries.path("items").get(0).path("taskId").asText());
        assertEquals(1, summaries.path("items").get(0).path("commitCount").asInt());
    }

    @Test
    void theDeadlineScanAsksAboutUpToFiftyTasksAtOnce() throws Exception {
        String others = java.util.stream.Stream.generate(() -> "," + UUID.randomUUID()).limit(49)
                .collect(java.util.stream.Collectors.joining());
        var summaries = JSON.readTree(read("task-git/" + WORKSPACE + "/" + TASK + others));

        assertEquals(1, summaries.path("items").size());
        assertEquals(TASK.toString(), summaries.path("items").get(0).path("taskId").asText());
        assertThrows(IllegalStateException.class,
                () -> read("task-git/" + WORKSPACE + "/" + TASK + others + "," + UUID.randomUUID()));
    }

    @Test
    void theProjectReadListsEveryLinkedTaskOfOneWorkspace() throws Exception {
        var facts = JSON.readTree(read("project-git/" + WORKSPACE));

        assertTrue(facts.path("complete").asBoolean());
        assertEquals(JSON.readTree(read("task-git/" + WORKSPACE + "/" + TASK)).path("items"), facts.path("tasks"));
        var foreign = JSON.readTree(read("project-git/" + FOREIGN_WORKSPACE));
        assertTrue(foreign.path("complete").asBoolean());
        assertEquals(0, foreign.path("tasks").size());
    }

    /** More than one batch of the board's own summary, and more than the earlier limit of 500. */
    @Test
    void aProjectWithManyLinkedTasksStaysComplete() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        UUID workspace = UUID.randomUUID();
        UUID repository = UUID.randomUUID();
        UUID commit = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories (id, workspace_id, provider, remote_repo_id, name, repository_url,
                        webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', '8', 'acme/large', 'https://github.com/acme/large', 'ref')
                """, repository, workspace);
        jdbc.update("""
                INSERT INTO git_commits (id, repository_id, sha, message, committed_at)
                VALUES (?, ?, ?, 'T-1 many', '2026-12-01T09:00:00Z')
                """, commit, repository, "b".repeat(40));
        jdbc.update("""
                INSERT INTO git_commit_task_links (commit_id, task_id, source_kind)
                SELECT ?, gen_random_uuid(), 'MESSAGE' FROM generate_series(1, 700)
                """, commit);

        var facts = JSON.readTree(read("project-git/" + workspace));

        assertTrue(facts.path("complete").asBoolean());
        assertEquals(700, facts.path("tasks").size());
    }

    @Test
    void theFailureContextOfARunNamesItsTasks() throws Exception {
        var context = JSON.readTree(read("failure-context/" + WORKSPACE + "/" + NEWER));

        assertEquals(FAILURE.toString(), context.path("failureId").asText());
        assertEquals("CI failure", context.path("label").asText());
        assertEquals("null", read("failure-context/" + FOREIGN_WORKSPACE + "/" + NEWER));
        var other = new ScopedReads("notification", KEY, owner -> origin);
        assertThrows(IllegalStateException.class, () -> other.get("gitci", "failure-context/" + WORKSPACE + "/" + NEWER));
        assertThrows(IllegalStateException.class, () -> read("failure-context/" + WORKSPACE + "/not-a-run"));
    }

    @Test
    void evidenceIsReadableForItsWorkspaceWhileTheLogLives() throws Exception {
        String stored = "{\"version\":1,\"errors\":[{\"id\":\"E1\",\"tool\":\"javac\",\"message\":\"broken\","
                + "\"file\":\"src/A.java\",\"line\":3}],\"totalErrors\":1,\"tests\":[],\"totalTests\":0,\"partial\":false}";
        String read = "failure-evidence/" + WORKSPACE + "/" + OLDER;
        UUID failure = UUID.randomUUID();
        database.update("""
                INSERT INTO ci_failures (id, pipeline_id, failure_key, stage_name, job_name, log_status, raw_log_snippet,
                        raw_log_reference, error_summary, log_ready_at, log_expires_at, log_truncated, log_bytes, log_digest,
                        log_event_id, evidence)
                VALUES (?, ?, 'workflow-run', 'build', 'test', 'READY', 'error', ?, 'error', now(),
                        now() + interval '1 hour', false, 5, ?, gen_random_uuid(), ?)
                """, failure, OLDER, "ci-log:" + failure, "a".repeat(64), stored);

        assertEquals("src/A.java", JSON.readTree(read(read)).path("errors").path(0).path("file").asText());
        assertEquals("null", read("failure-evidence/" + FOREIGN_WORKSPACE + "/" + OLDER));
        assertEquals("null", read("failure-evidence/" + WORKSPACE + "/" + NEWER));
        assertEquals("null", withoutEvidence.apply(
                new String[] {"", "", "", "", "failure-evidence", WORKSPACE.toString(), OLDER.toString()}));
        var other = new ScopedReads("notification", KEY, owner -> origin);
        assertThrows(IllegalStateException.class, () -> other.get("gitci", read));
        database.update("UPDATE ci_failures SET evidence = '{broken' WHERE id = ?", failure);
        assertEquals("null", read(read));
        database.update("UPDATE ci_failures SET evidence = ?, log_ready_at = now() - interval '2 hours',"
                + " log_expires_at = now() - interval '1 hour' WHERE id = ?", stored, failure);
        assertEquals("null", read(read));
        database.update("DELETE FROM ci_failures WHERE id = ?", failure);
    }

    @Test
    void anotherWorkspaceLearnsNothingAboutTheTask() throws Exception {
        assertEquals("null", read("task-attempt/" + FOREIGN_WORKSPACE + "/" + TASK));
        assertEquals("null", read("linked-attempt/" + FOREIGN_WORKSPACE + "/" + TASK + "/" + encoded("900")));
        String foreign = read("task-git/" + FOREIGN_WORKSPACE + "/" + TASK);
        assertFalse(foreign.contains("acme"));
        assertEquals(0, JSON.readTree(foreign).path("items").size());
    }

    @Test
    void onlyAiMayAskAndOnlyWithWellFormedArguments() {
        List<String> reads = List.of("task-attempt/" + WORKSPACE + "/" + TASK,
                "linked-attempt/" + WORKSPACE + "/" + TASK + "/" + encoded("900"),
                "task-git/" + WORKSPACE + "/" + TASK, "project-git/" + WORKSPACE);
        for (String caller : List.of("gateway", "auth", "board", "notification", "gitci")) {
            var other = new ScopedReads(caller, KEY, owner -> origin);
            for (String resource : reads) {
                assertThrows(IllegalStateException.class, () -> other.get("gitci", resource), caller + resource);
            }
        }
        for (String resource : List.of("task-attempt/" + WORKSPACE, "task-git/" + WORKSPACE + "/not-a-task",
                "linked-attempt/" + WORKSPACE + "/" + TASK + "/a.b", "linked-attempt/" + WORKSPACE + "/" + TASK)) {
            assertThrows(IllegalStateException.class, () -> read(resource), resource);
        }
    }

    private static String encoded(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(String resource) {
        return new ScopedReads("ai", KEY, owner -> origin).get("gitci", resource);
    }
}
