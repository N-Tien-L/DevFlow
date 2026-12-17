package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.CiFailureRecordedEvent;
import io.devflow.gitci.api.CiFailureClusterRequest;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "devflow.gitci.clustering.enabled=true",
        "devflow.gitci.clustering.poll-ms=86400000",
        "devflow.gitci.clustering.retention-ms=86400000",
        "devflow.gitci.clustering.mutation-capacity=4",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.gitci.ci.retention-enabled=false"
})
class CiFailureClusterIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        r.add("spring.flyway.enabled", () -> true);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider jwt;
    @MockitoSpyBean CiFailureClusterWorker worker;
    @Autowired CiFailureClusterStore store;
    @Autowired MeterRegistry metrics;
    @Autowired ApplicationEventPublisher events;
    @Autowired ConfigurableApplicationContext context;
    @Autowired CiLogFetchWorker fetch;
    @Autowired CiFailureEventOutbox outbox;
    @MockitoBean GitHubActionsReadClient github;
    private UUID member;
    private UUID outsider;
    private UUID workspace;
    private UUID repository;
    private UUID foreignRepository;

    @BeforeEach
    void setup() {
        doNothing().when(worker).wake();
        jdbc.update("DELETE FROM repositories");
        member = user();
        outsider = user();
        workspace = workspace(member);
        repository = repository(workspace);
        foreignRepository = repository(workspace(outsider));
    }

    @Test
    void validatesScopeAndInputBeforeScheduling() throws Exception {
        UUID failure = ready(foreignRepository, "1", "ValueError: private data");
        mvc.perform(get("/api/v1/gitci/failures/clusters")
                        .param("workspaceId", workspace.toString()).param("repositoryId", repository.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/gitci/failures/clusters").header("Authorization", "Bearer dfp_unusable")
                        .param("workspaceId", workspace.toString()).param("repositoryId", repository.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/gitci/failures/clusters").header("Authorization", bearer(outsider))
                        .param("workspaceId", workspace.toString()).param("repositoryId", repository.toString()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/gitci/failures/clusters").header("Authorization", bearer(member))
                        .param("workspaceId", workspace.toString()).param("repositoryId", foreignRepository.toString()))
                .andExpect(status().isNotFound());
        submit(outsider, workspace, repository, failure, 404);
        submit(member, workspace, foreignRepository, failure, 404);
        submit(member, workspace, repository, failure, 404);
        browse(0, 51).andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        mvc.perform(post("/api/v1/gitci/failures/cluster").header("Authorization", bearer(member))
                        .contentType(MediaType.APPLICATION_JSON).content("{invalid"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_cluster_jobs", Long.class)).isZero();
    }

    @Test
    void racesSubmissionsAndReplayAndCountsLateArrivalOnce() throws Exception {
        UUID failure = ready(repository, "30", "ValueError: request 101 failed");
        UUID older = ready(repository, "20", "ValueError: request 202 failed");
        try (var callers = Executors.newFixedThreadPool(2)) {
            Callable<Void> request = () -> {
                submit(member, workspace, repository, failure, 202).andExpect(jsonPath("$.status").value("PENDING"));
                return null;
            };
            var left = callers.submit(request);
            var right = callers.submit(request);
            left.get();
            right.get();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_cluster_jobs WHERE failure_id=?", Long.class, failure))
                .isEqualTo(1);
        events.publishEvent(new CiFailureRecordedEvent(UUID.randomUUID(), workspace, repository,
                pipeline(failure), failure, UUID.randomUUID(), java.time.Instant.now()));
        MDC.put("correlationId", "test-previous");
        double before = metrics.counter("devflow.gitci.ci.cluster.created").count();
        try {
            worker.runOne();
            assertThat(MDC.get("correlationId")).isEqualTo("test-previous");
        } finally {
            MDC.remove("correlationId");
        }
        assertThat(metrics.counter("devflow.gitci.ci.cluster.created").count()).isEqualTo(before + 1);
        submit(member, workspace, repository, failure, 200).andExpect(jsonPath("$.method").value("SEED"));
        submit(member, workspace, repository, older, 202);
        worker.runOne();
        browse(0, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].count").value(2))
                .andExpect(jsonPath("$.items[0].label").value("ValueError"))
                .andExpect(jsonPath("$.items[0].method").value("SEED"))
                .andExpect(jsonPath("$.items[0].attempts[0].runId").value("30"))
                .andExpect(jsonPath("$.items[0].attempts[1].method").value("STACK_HASH"))
                .andExpect(jsonPath("$.items[0].attempts[1].similarity").doesNotExist())
                .andExpect(jsonPath("$.items[0].attempts[0].rawLogSnippet").doesNotExist());
        submit(member, workspace, repository, failure, 429).andExpect(header().exists("Retry-After"));
    }

    @Test
    void retainedHashSurvivesLogExpiryAndExpiredLeaseCannotFinalize() throws Exception {
        UUID first = ready(repository, "1", "ValueError");
        submit(member, workspace, repository, first, 202);
        var stale = store.claim();
        jdbc.update("UPDATE ci_failure_cluster_jobs SET lease_until=clock_timestamp()-interval '1 minute' WHERE failure_id=?", first);
        jdbc.update("UPDATE ci_failures SET log_status='EXPIRED',raw_log_snippet=NULL WHERE id=?", first);
        assertThat(store.assign(stale, null)).isNull();
        worker.runOne();
        assertThat(jdbc.queryForObject("SELECT status FROM ci_failure_cluster_jobs WHERE failure_id=?", String.class, first))
                .isEqualTo("ASSIGNED");

        UUID old = ready(repository, "2", "ValueError");
        jdbc.update("UPDATE ci_failures SET log_status='EXPIRED',raw_log_snippet=NULL WHERE id=?", old);
        submit(member, workspace, repository, old, 409);

        jdbc.update("DELETE FROM ci_pipelines WHERE id=?", pipeline(first));
        store.purge();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_clusters", Long.class)).isZero();
    }

    @Test
    void readyQueuesClusteringAndSummaryBeforePublishingTheWake() throws Exception {
        UUID failure = ready(repository, "1", "ValueError");
        UUID pipeline = pipeline(failure);
        jdbc.update("""
                UPDATE ci_failures SET log_status='PENDING',raw_log_snippet=NULL,log_event_id=NULL
                WHERE id=?
                """, failure);
        jdbc.update("INSERT INTO ci_log_fetch_jobs(pipeline_id,failure_id) VALUES (?,?)", pipeline, failure);
        when(github.fetch(any(), anyLong())).thenReturn(archive("ValueError: synthetic failure\n"));
        var seen = new AtomicReference<CiFailureRecordedEvent>();
        ApplicationListener<PayloadApplicationEvent<?>> listener = event -> {
            if (event.getPayload() instanceof CiFailureRecordedEvent recorded && recorded.failureId().equals(failure)) {
                seen.set(recorded);
            }
        };
        var multicaster = context.getBean(AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
                ApplicationEventMulticaster.class);
        multicaster.addApplicationListener(listener);
        try {
            fetch.runOne();
        } finally {
            multicaster.removeApplicationListener(listener);
        }
        assertThat(seen.get()).isNotNull();
        assertThat(seen.get().pipelineId()).isEqualTo(pipeline);
        UUID jobEvent = jdbc.queryForObject(
                "SELECT event_id FROM ci_failure_cluster_jobs WHERE failure_id=?", UUID.class, failure);
        assertThat(jobEvent).isEqualTo(seen.get().eventId());
        assertThat(jdbc.queryForObject("SELECT normalized_hash FROM ci_failures WHERE id=?", String.class, failure))
                .matches("[0-9a-f]{64}");
        assertThat(jdbc.queryForObject(
                "SELECT status FROM ci_failure_event_outbox WHERE failure_id=?", String.class, failure)).isEqualTo("PENDING");

        submit(member, workspace, repository, failure, 202);
        worker.runOne();
        outbox.dispatch();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM ci_failure_event_outbox WHERE failure_id=?", String.class, failure)).isEqualTo("PUBLISHED");
        submit(member, workspace, repository, failure, 200);
    }

    @Test
    void unusableAndExhaustedWorkCannotBeRestarted() throws Exception {
        UUID empty = ready(repository, "1", "[redacted]");
        submit(member, workspace, repository, empty, 409);
        UUID secretOnly = ready(repository, "11", "Authorization: Bearer super-secret-token-123456");
        submit(member, workspace, repository, secretOnly, 409);
        UUID exhausted = ready(repository, "2", "ValueError");
        submit(member, workspace, repository, exhausted, 202);
        jdbc.update("""
                UPDATE ci_failure_cluster_jobs
                SET status='PROCESSING',attempts=5,claim_token=?,lease_until=clock_timestamp()-interval '1 second'
                WHERE failure_id=?
                """, UUID.randomUUID(), exhausted);
        double before = metrics.counter("devflow.gitci.ci.cluster.failed", "code", "lease_exhausted").count();
        worker.runOne();
        submit(member, workspace, repository, exhausted, 409);
        assertThat(metrics.counter("devflow.gitci.ci.cluster.failed", "code", "lease_exhausted").count())
                .isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_failure_clusters", Long.class)).isZero();
    }

    @Test
    void groupsArePaginatedAndAttemptsAreBounded() throws Exception {
        for (int run = 1; run <= 7; run++) {
            UUID failure = ready(repository, String.valueOf(run), run == 1 ? "TypeError" : "ValueError");
            store.submit(new CiFailureClusterRequest(workspace, repository, failure),
                    UUID.randomUUID(), true);
            worker.runOne();
        }
        browse(0, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items[0].count").value(6))
                .andExpect(jsonPath("$.items[0].attempts.length()").value(5))
                .andExpect(jsonPath("$.items[0].attempts[0].runId").value("7"));
        browse(1, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].attempts[0].runId").value("1"));
    }

    @Test
    void activityIncludesTheFailureIdOfTheLatestAttempt() throws Exception {
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'Board') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Doing',0,'IN_PROGRESS') RETURNING id
                """, UUID.class, board);
        UUID task = jdbc.queryForObject("INSERT INTO tasks(column_id,title,position) VALUES (?,'Fix CI',0) RETURNING id",
                UUID.class, column);
        UUID failure = ready(repository, "1", "ValueError");
        UUID commit = jdbc.queryForObject("""
                INSERT INTO git_commits(repository_id,sha,message,committed_at)
                VALUES (?,?,'Fix CI',clock_timestamp()) RETURNING id
                """, UUID.class, repository, "c".repeat(40));
        jdbc.update("INSERT INTO git_commit_task_links(commit_id,task_id,source_kind) VALUES (?,?,'MESSAGE')",
                commit, task);

        String path = "/api/v1/gitci/workspaces/{workspace}/tasks/{task}/activity";
        mvc.perform(get(path, workspace, task).header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ciRuns[0].repositoryId").value(repository.toString()))
                .andExpect(jsonPath("$.ciRuns[0].failureId").value(failure.toString()));
        jdbc.update("UPDATE ci_failures SET log_status='PERMISSION_DENIED', log_ready_at=NULL WHERE id=?", failure);
        mvc.perform(get(path, workspace, task).header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ciRuns[0].failureId").doesNotExist());
        jdbc.update("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,run_attempt,commit_sha,branch,status)
                VALUES (?,'1',2,?,'main','SUCCESS')
                """, repository, "c".repeat(40));
        mvc.perform(get(path, workspace, task).header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ciRuns[0].repositoryId").value(repository.toString()))
                .andExpect(jsonPath("$.ciRuns[0].runAttempt").value(2))
                .andExpect(jsonPath("$.ciRuns[0].failureId").doesNotExist());
    }

    private static GitHubActionsReadClient.Archive archive(String snippet) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("0_test.txt"));
            zip.write(snippet.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new GitHubActionsReadClient.Archive(bytes.toByteArray(),
                List.of(new GitHubActionsReadClient.Job(1L, "test", true, List.of())), false);
    }

    private ResultActions submit(UUID actor, UUID ws, UUID repo, UUID failure, int code)
            throws Exception {
        return mvc.perform(post("/api/v1/gitci/failures/cluster").header("Authorization", bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"workspaceId":"%s","repositoryId":"%s","failureId":"%s"}
                                """.formatted(ws, repo, failure)))
                .andExpect(status().is(code));
    }

    private ResultActions browse(int page, int size) throws Exception {
        return mvc.perform(get("/api/v1/gitci/failures/clusters").header("Authorization", bearer(member))
                .param("workspaceId", workspace.toString()).param("repositoryId", repository.toString())
                .param("page", String.valueOf(page)).param("size", String.valueOf(size)));
    }

    private String bearer(UUID user) {
        return "Bearer " + jwt.generateAccessToken(user, user + "@devflow.test");
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'test-hash','User')", id, id + "@devflow.test");
        return id;
    }

    private UUID workspace(UUID user) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'Test',?,?)", id, id.toString(), user);
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'OWNER')", id, user);
        return id;
    }

    private UUID repository(UUID workspaceId) {
        return jdbc.queryForObject("""
                INSERT INTO repositories(workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref)
                VALUES (?,'GITHUB',?,'test','https://github.com/devflow/test','test:clustering') RETURNING id
                """, UUID.class, workspaceId, UUID.randomUUID().toString());
    }

    private UUID ready(UUID repositoryId, String runId, String snippet) {
        UUID failure = UUID.randomUUID();
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,commit_sha,branch,status,finished_at)
                VALUES (?,?,?,'main','FAILED',to_timestamp(CAST(? AS integer))) RETURNING id
                """, UUID.class, repositoryId, runId, "c".repeat(40), runId);
        jdbc.update("""
                INSERT INTO ci_failures(id,pipeline_id,failure_key,stage_name,job_name,log_status,
                    raw_log_reference,raw_log_snippet,log_bytes,log_digest,log_event_id,log_ready_at,log_expires_at)
                VALUES (?,?,'workflow-run','test','test','READY',?,?,octet_length(CAST(? AS text)),?,?,
                    clock_timestamp(),clock_timestamp()+interval '1 hour')
                """, failure, pipeline, "ci-log:" + failure, snippet, snippet, "a".repeat(64), UUID.randomUUID());
        return failure;
    }

    private UUID pipeline(UUID failure) {
        return jdbc.queryForObject("SELECT pipeline_id FROM ci_failures WHERE id=?", UUID.class, failure);
    }
}
