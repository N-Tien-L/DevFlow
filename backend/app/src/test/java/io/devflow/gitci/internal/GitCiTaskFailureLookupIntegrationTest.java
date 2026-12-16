package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-060 PostgreSQL 17 integration tests for the GitCI task-failure read contract.
 *
 * <p>Locks the traps documented for this contract:
 * <ul>
 *   <li><b>B4</b> - {@code ci_failed_task_links} (V39) is the only authoritative task link.
 *       {@code ci_failures.related_task_id} is NULL for webhook-ingested failures and must never
 *       be joined or filtered on.</li>
 *   <li><b>B5</b> - the winning attempt is selected by
 *       {@code COALESCE(finished_at, started_at, created_at) DESC, run_attempt DESC, id DESC}
 *       <em>before</em> {@code log_status} is inspected; {@code log_status = 'READY'} is never a
 *       filter, so a newer pending/failed attempt never loses to an older ready one.</li>
 *   <li><b>O5</b> - an explicit {@code pipelineId} matches the internal attempt UUID or the provider
 *       run id, but only when linked to the requested task inside the requested workspace.</li>
 * </ul>
 */
@Testcontainers
@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.gitci.clustering.enabled=false",
        "devflow.board.git.auto-transition-enabled=false"
})
class GitCiTaskFailureLookupIntegrationTest {

    private static final String SHA_NEW = "a".repeat(40);
    private static final String SHA_OLD = "b".repeat(40);
    private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t060_lookup")
            .withUsername("devflow")
            .withPassword("devflow_t060_lookup");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired
    private GitCiApi gitCiApi;

    @Autowired
    private JdbcTemplate jdbc;

    // ---------------------------------------------------------------- B4: link table only

    @Test
    @DisplayName("B4: a failure row populated only in ci_failures.related_task_id does not match")
    void relatedTaskIdAloneIsNotATaskLink() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID pipeline = pipeline(repository, "7001", 1, "FAILED", T0, T0.plusSeconds(60), SHA_NEW);
        failure(pipeline, "READY", "GITHUB_403", task);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .as("ci_failures.related_task_id is NULL in webhook ingestion and is never the task link")
                .isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, pipeline.toString())).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "7001")).isEmpty();
    }

    @Test
    @DisplayName("B4: linked attempt maps ci_failed_task_links to the aggregate workflow-run failure")
    void linkedAttemptUsesTheWorkflowRunAggregateRow() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace, "repo-linked");

        UUID pipeline = pipeline(repository, "7101", 1, "FAILED", T0, T0.plusSeconds(30), SHA_NEW);
        link(pipeline, task);
        UUID aggregate = failure(pipeline, "PENDING", null, null);
        // A per-job failure row for the same attempt must never be chosen as the attempt summary.
        jdbc.update("""
                INSERT INTO ci_failures(pipeline_id,failure_key,stage_name,job_name,log_status)
                VALUES (?,'job:9','unit','unit-tests','PENDING')
                """, pipeline);

        TaskFailedCiAttempt attempt = gitCiApi.findLatestFailedAttemptForTask(workspace, task).orElseThrow();
        assertThat(attempt.pipelineId()).isEqualTo(pipeline);
        assertThat(attempt.failureId()).isEqualTo(aggregate);
        assertThat(attempt.providerRunId()).isEqualTo("7101");
        assertThat(attempt.runAttempt()).isEqualTo(1);
        assertThat(attempt.logStatus()).isEqualTo("PENDING");
        assertThat(attempt.logErrorCode()).isNull();
        assertThat(attempt.commitSha()).isEqualTo(SHA_NEW);
        assertThat(attempt.repoName()).isEqualTo("repo-linked");
        assertThat(attempt.occurredAt()).isEqualTo(T0.plusSeconds(30));
    }

    @Test
    @DisplayName("B4: an attempt without any workflow-run failure row still resolves with null metadata")
    void attemptWithoutAggregateFailureRowResolvesWithNulls() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID pipeline = pipeline(repository, "7201", 1, "FAILED", T0, T0.plusSeconds(10), SHA_NEW);
        link(pipeline, task);

        TaskFailedCiAttempt attempt = gitCiApi.findLatestFailedAttemptForTask(workspace, task).orElseThrow();
        assertThat(attempt.pipelineId()).isEqualTo(pipeline);
        assertThat(attempt.failureId()).isNull();
        assertThat(attempt.logStatus()).isNull();
        assertThat(attempt.logErrorCode()).isNull();
        assertThat(attempt.commitSha()).isEqualTo(SHA_NEW);
        assertThat(attempt.repoName()).isEqualTo("repo-name");
        assertThat(attempt.providerRunId()).isEqualTo("7201");
        assertThat(attempt.runAttempt()).isEqualTo(1);
        assertThat(attempt.occurredAt()).isEqualTo(T0.plusSeconds(10));
    }

    @Test
    @DisplayName("No ci_failed_task_links row (pre-V39, unbackfilled) returns empty")
    void missingLinkRowReturnsEmpty() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);
        // The task has CI history, but nothing was ever linked to it.
        pipeline(repository, "7301", 1, "FAILED", T0, T0.plusSeconds(20), SHA_NEW);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task)).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "7301")).isEmpty();
    }

    // ------------------------------------------------------- strict (workspace, task) scope

    @Test
    @DisplayName("A task in another workspace returns empty and never leaks across tenants")
    void taskInAnotherWorkspaceReturnsEmpty() {
        UUID workspaceA = workspace();
        UUID workspaceB = workspace();
        UUID taskB = task(workspaceB);
        UUID repositoryB = repository(workspaceB);

        UUID pipelineB = pipeline(repositoryB, "7401", 1, "FAILED", T0, T0.plusSeconds(40), SHA_NEW);
        link(pipelineB, taskB);
        failure(pipelineB, "READY", null, null);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspaceA, taskB)).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspaceA, taskB, "7401")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspaceA, taskB, pipelineB.toString())).isEmpty();

        // Same task id, correct workspace: the row is there, so the emptiness above is scoping.
        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspaceB, taskB)).isPresent();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspaceB, taskB, "7401")).isPresent();
    }

    @Test
    @DisplayName("A newer pipeline in another workspace never wins over the caller's workspace link")
    void newestAttemptIsScopedToTheCallersWorkspace() {
        UUID workspaceA = workspace();
        UUID workspaceB = workspace();
        UUID taskA = task(workspaceA);
        UUID repositoryA = repository(workspaceA);
        UUID repositoryB = repository(workspaceB);

        UUID ownPipeline = pipeline(repositoryA, "7501", 1, "FAILED", T0, T0.plusSeconds(10), SHA_OLD);
        link(ownPipeline, taskA);
        // Newer, same task id, but a repository owned by workspace B.
        UUID foreignPipeline = pipeline(repositoryB, "7502", 1, "FAILED", T0, T0.plusSeconds(90), SHA_NEW);
        link(foreignPipeline, taskA);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspaceA, taskA))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId)
                .isEqualTo(ownPipeline);
        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspaceB, taskA))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId)
                .isEqualTo(foreignPipeline);
    }

    // -------------------------------------------------- O2: chronology before log status

    @Test
    @DisplayName("O2: a newer failed run at run_attempt 1 beats an older failed run at run_attempt 2")
    void newerRunAtAttemptOneBeatsOlderRunAtAttemptTwo() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID olderAttemptTwo = pipeline(repository, "7601", 2, "FAILED", T0, T0.plusSeconds(60), SHA_OLD);
        link(olderAttemptTwo, task);
        failure(olderAttemptTwo, "READY", null, null);

        UUID newerAttemptOne = pipeline(repository, "7602", 1, "FAILED", T0.plusSeconds(300), T0.plusSeconds(360), SHA_NEW);
        link(newerAttemptOne, task);
        failure(newerAttemptOne, "READY", null, null);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .as("COALESCE(finished_at, started_at, created_at) DESC must outrank run_attempt DESC")
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::runAttempt,
                        TaskFailedCiAttempt::providerRunId)
                .containsExactly(newerAttemptOne, 1, "7602");
    }

    @Test
    @DisplayName("O2: run_attempt DESC only breaks ties inside one run; started_at is used without finished_at")
    void tiesWithinOneRunFallBackToRunAttemptAndStartedAt() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID firstAttempt = pipeline(repository, "7701", 1, "FAILED", T0, null, SHA_OLD);
        link(firstAttempt, task);
        UUID secondAttempt = pipeline(repository, "7701", 2, "FAILED", T0, null, SHA_NEW);
        link(secondAttempt, task);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::runAttempt)
                .containsExactly(secondAttempt, 2);
    }

    @Test
    @DisplayName("O2: created_at is the last resort when both timestamps are missing")
    void created_atIsTheChronologyFallback() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID finishedRun = pipeline(repository, "7801", 2, "FAILED", null, null, SHA_OLD);
        jdbc.update("UPDATE ci_pipelines SET created_at=? WHERE id=?",
                Timestamp.from(T0.plusSeconds(10)), finishedRun);
        link(finishedRun, task);

        UUID newerCreatedRun = pipeline(repository, "7802", 1, "FAILED", null, null, SHA_NEW);
        jdbc.update("UPDATE ci_pipelines SET created_at=? WHERE id=?",
                Timestamp.from(T0.plusSeconds(500)), newerCreatedRun);
        link(newerCreatedRun, task);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId)
                .isEqualTo(newerCreatedRun);
    }

    @Test
    @DisplayName("O2/B5: the winning attempt is chosen before log_status, never by log_status='READY'")
    void newestAttemptWinsEvenWhenItsLogIsNotReady() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID readyButOlder = pipeline(repository, "7901", 1, "FAILED", T0, T0.plusSeconds(60), SHA_OLD);
        link(readyButOlder, task);
        failure(readyButOlder, "READY", null, null);

        UUID pendingButNewer = pipeline(repository, "7902", 1, "FAILED", T0.plusSeconds(400), T0.plusSeconds(460),
                SHA_NEW);
        link(pendingButNewer, task);
        failure(pendingButNewer, "PENDING", null, null);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .as("a READY older attempt must not shadow the newer in-flight attempt")
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::logStatus)
                .containsExactly(pendingButNewer, "PENDING");
    }

    @Test
    @DisplayName("O2/B5: every terminal log_status is surfaced verbatim from the newest attempt")
    void terminalLogStatusesAreSurfacedVerbatim() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID ready = pipeline(repository, "8001", 1, "FAILED", T0, T0.plusSeconds(10), SHA_OLD);
        link(ready, task);
        failure(ready, "READY", null, null);

        UUID denied = pipeline(repository, "8002", 2, "FAILED", T0.plusSeconds(100), T0.plusSeconds(160), SHA_NEW);
        link(denied, task);
        failure(denied, "PERMISSION_DENIED", "GITHUB_403", null);

        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::logStatus,
                        TaskFailedCiAttempt::logErrorCode)
                .containsExactly(denied, "PERMISSION_DENIED", "GITHUB_403");
    }

    // ------------------------------------------------- O5: explicit pipelineId, task-linked

    @Test
    @DisplayName("O5: an explicit pipelineId matches the internal attempt UUID and the provider run id")
    void explicitPipelineIdMatchesInternalUuidOrProviderRunId() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID older = pipeline(repository, "8101", 1, "FAILED", T0, T0.plusSeconds(10), SHA_OLD);
        link(older, task);
        failure(older, "FAILED", "LOG_TIMEOUT", null);

        UUID newer = pipeline(repository, "8101", 2, "FAILED", T0.plusSeconds(200), T0.plusSeconds(260), SHA_NEW);
        link(newer, task);
        failure(newer, "READY", null, null);

        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, older.toString()))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::logStatus)
                .containsExactly(older, "FAILED");
        // The provider run id covers both attempts: chronology still selects the newest one.
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "8101"))
                .get()
                .extracting(TaskFailedCiAttempt::pipelineId, TaskFailedCiAttempt::runAttempt)
                .containsExactly(newer, 2);
        // An exact internal UUID resolves even when it is not the newest attempt.
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, older.toString()))
                .get()
                .extracting(TaskFailedCiAttempt::failureId)
                .isNotNull();
    }

    @Test
    @DisplayName("O5: another task's pipelineId in the same workspace matches nothing")
    void explicitPipelineIdOfAnotherTaskInTheSameWorkspaceReturnsEmpty() {
        UUID workspace = workspace();
        UUID task = task(workspace, "Task A");
        UUID otherTask = task(workspace, "Task B");
        UUID repository = repository(workspace);

        UUID otherPipeline = pipeline(repository, "8201", 1, "FAILED", T0, T0.plusSeconds(30), SHA_NEW);
        link(otherPipeline, otherTask);
        failure(otherPipeline, "READY", null, null);

        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, otherPipeline.toString())).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "8201")).isEmpty();
        // The other task itself still resolves it, so the emptiness above is the task scope.
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, otherTask, otherPipeline.toString())).isPresent();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, otherTask, "8201")).isPresent();
    }

    @Test
    @DisplayName("O5: unlinked, unknown, blank and null pipelineId values return empty")
    void unlinkedOrBlankPipelineIdReturnsEmpty() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID unlinked = pipeline(repository, "8301", 1, "FAILED", T0, T0.plusSeconds(10), SHA_NEW);
        failure(unlinked, "READY", null, null);

        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, unlinked.toString())).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "8301")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "does-not-exist")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "   ")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, null)).isEmpty();
    }

    @Test
    @DisplayName("O5: pipelineId is bound as a parameter, never interpolated (injection-shaped input is inert)")
    void pipelineIdIsParameterized() {
        UUID workspace = workspace();
        UUID task = task(workspace);
        UUID repository = repository(workspace);

        UUID pipeline = pipeline(repository, "8401", 1, "FAILED", T0, T0.plusSeconds(10), SHA_NEW);
        link(pipeline, task);
        failure(pipeline, "READY", null, null);

        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "' OR '1'='1")).isEmpty();
        assertThat(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, "%' OR 1=1 --")).isEmpty();
        assertThat(gitCiApi.findLatestFailedAttemptForTask(workspace, task)).isPresent();
    }

    // ---------------------------------------------------------------- contract null tolerance

    @Test
    @DisplayName("TaskFailedCiAttempt tolerates every nullable component")
    void recordToleratesNullableComponents() {
        TaskFailedCiAttempt attempt = new TaskFailedCiAttempt(
                UUID.randomUUID(), null, 1, null, null, null, null, null, null);

        assertThat(attempt.pipelineId()).isNotNull();
        assertThat(attempt.providerRunId()).isNull();
        assertThat(attempt.runAttempt()).isEqualTo(1);
        assertThat(attempt.failureId()).isNull();
        assertThat(attempt.logStatus()).isNull();
        assertThat(attempt.logErrorCode()).isNull();
        assertThat(attempt.commitSha()).isNull();
        assertThat(attempt.repoName()).isNull();
        assertThat(attempt.occurredAt()).isNull();
    }

    // ----------------------------------------------------------------------------- fixtures

    private UUID workspace() {
        UUID user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'test-hash','T-060 User')
                """, user, "t060-" + user + "@devflow.test");
        UUID workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'T-060 Workspace',?,?)",
                workspace, "t060-" + workspace, user);
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'OWNER')",
                workspace, user);
        return workspace;
    }

    private UUID task(UUID workspaceId) {
        return task(workspaceId, "T-060 task");
    }

    private UUID task(UUID workspaceId, String title) {
        UUID board = jdbc.queryForObject(
                "INSERT INTO boards(workspace_id,name) VALUES (?,?) RETURNING id",
                UUID.class, workspaceId, "T-060 board " + title);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'To Do',0,'TODO') RETURNING id
                """, UUID.class, board);
        return jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,position,priority) VALUES (?,?,0,'MEDIUM') RETURNING id
                """, UUID.class, column, title);
    }

    private UUID repository(UUID workspaceId) {
        return repository(workspaceId, "repo-name");
    }

    private UUID repository(UUID workspaceId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref)
                VALUES (?,?,'GITHUB',?,?,?,'test:t060:repo')
                """, id, workspaceId, id.toString(), name,
                "https://github.com/devflow-test/" + name);
        return id;
    }

    private UUID pipeline(UUID repositoryId, String providerRunId, int runAttempt, String status,
            Instant startedAt, Instant finishedAt, String commitSha) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO ci_pipelines(id,repository_id,pipeline_id,run_attempt,commit_sha,branch,status,
                    provider_status,provider_conclusion,started_at,finished_at)
                VALUES (?,?,?,?,?,'main',?,'completed','failure',?,?)
                """, id, repositoryId, providerRunId, runAttempt, commitSha, status,
                startedAt == null ? null : Timestamp.from(startedAt),
                finishedAt == null ? null : Timestamp.from(finishedAt));
        return id;
    }

    private UUID failure(UUID pipelineId, String logStatus, String logErrorCode, UUID relatedTaskId) {
        UUID id = UUID.randomUUID();
        if (!"READY".equals(logStatus)) {
            jdbc.update("""
                    INSERT INTO ci_failures(id,pipeline_id,failure_key,stage_name,job_name,log_status,log_error_code,
                        related_task_id)
                    VALUES (?,?,'workflow-run','workflow','aggregate',?,?,?)
                    """, id, pipelineId, logStatus, logErrorCode, relatedTaskId);
            return id;
        }
        // V19 ck_ci_log_ready: a READY row must carry a complete, self-consistent log projection
        // and a null log_error_code.
        String snippet = "synthetic T-060 log for " + id;
        jdbc.update("""
                INSERT INTO ci_failures(id,pipeline_id,failure_key,stage_name,job_name,log_status,log_error_code,
                    related_task_id,raw_log_snippet,raw_log_reference,log_bytes,log_digest,log_event_id,
                    log_ready_at,log_expires_at)
                VALUES (?,?,'workflow-run','workflow','aggregate','READY',NULL,?,?,?,octet_length(CAST(? AS text)),?,
                    ?,clock_timestamp(),clock_timestamp()+interval '1 hour')
                """, id, pipelineId, relatedTaskId, snippet, "ci-log:" + id, snippet,
                "a".repeat(64), UUID.randomUUID());
        return id;
    }

    private void link(UUID pipelineId, UUID taskId) {
        jdbc.update("INSERT INTO ci_failed_task_links(pipeline_id,task_id) VALUES (?,?)", pipelineId, taskId);
    }
}
