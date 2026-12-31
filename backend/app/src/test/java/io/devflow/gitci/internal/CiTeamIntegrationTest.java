package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The failure context, recovery, verification, CI status, dismissal and the failures of a board. */
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "devflow.gitci.resolutions.enabled=true",
        "devflow.gitci.clustering.enabled=true",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.gitci.ci.retention-enabled=false"
})
class CiTeamIntegrationTest extends SharedPostgresDatabase {
    static final Database DB = newPostgresDatabase();
    private static final long BUILD = 11L;
    private static final long LINT = 22L;
    private static final String FIX = "Set Java 21 in setup-java of the workflow.";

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
    @Autowired ObjectMapper json;
    @Autowired GitCiApi gitCi;
    private UUID member;
    private UUID outsider;
    private UUID workspace;
    private UUID board;
    private UUID repository;
    private UUID group;
    private UUID task;
    private int runs;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM repositories");
        member = user();
        outsider = user();
        workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'Team',?,?)", workspace,
                workspace.toString(), member);
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'OWNER')", workspace, member);
        board = UUID.randomUUID();
        repository = repository("acme/api", board);
        group = group();
        task = UUID.randomUUID();
    }

    @Test
    void theContextNamesTheGroupTasksAndASafeLabel() {
        Run run = failed(BUILD, "main", group, task);
        CiFailureContext context = context(run);
        assertThat(context.failureId()).isEqualTo(run.failure());
        assertThat(context.repositoryId()).isEqualTo(repository);
        assertThat(context.groupId()).isEqualTo(group);
        assertThat(context.groupingFinished()).isTrue();
        assertThat(context.label()).isNotBlank();
        assertThat(context.taskIds()).containsExactly(task);
        assertThat(context.superseded()).isFalse();
        assertThat(context.teamFixFailureId()).isNull();
        assertThat(context.repeated()).isFalse();
        assertThat(gitCi.findFailureContext(UUID.randomUUID(), run.pipeline())).isEmpty();
        assertThat(gitCi.findFailureContext(workspace, UUID.randomUUID())).isEmpty();
    }

    @Test
    void groupingIsOpenOnlyWhileAGroupMayStillBeAssigned() {
        Run run = failed(BUILD, "main", null, task);
        for (String log : new String[] {"PENDING", "FETCHING", "RETRY_WAIT"}) {
            jdbc.update("UPDATE ci_failures SET log_status=? WHERE id=?", log, run.failure());
            assertThat(context(run).groupingFinished()).as(log).isFalse();
        }
        for (String log : new String[] {"FAILED", "UNAVAILABLE", "EXPIRED"}) {
            jdbc.update("UPDATE ci_failures SET log_status=? WHERE id=?", log, run.failure());
            assertThat(context(run).groupingFinished()).as(log).isTrue();
        }
        jdbc.update("""
                INSERT INTO ci_failure_cluster_jobs(failure_id,event_id,correlation_id,next_attempt_at)
                VALUES (?,gen_random_uuid(),gen_random_uuid(),now() + interval '1 day')
                """, run.failure());
        assertThat(context(run).groupingFinished()).isFalse();
        jdbc.update("UPDATE ci_failure_cluster_jobs SET status='SKIPPED' WHERE failure_id=?", run.failure());
        assertThat(context(run).groupingFinished()).isTrue();
    }

    @Test
    void aNewerFailureOfTheTaskOrAPassOnTheBranchSupersedes() throws Exception {
        Run run = failed(BUILD, "main", group, task);
        // Neither another task on the same branch, another workflow, nor a pass of another branch counts.
        failed(BUILD, "main", group, UUID.randomUUID());
        failed(LINT, "main", group, task);
        passed(BUILD, "other");
        assertThat(context(run).superseded()).isFalse();
        failed(BUILD, "other", group, task);
        assertThat(context(run).superseded()).isTrue();

        Run second = failed(BUILD, "release", group, task);
        assertThat(context(second).superseded()).isFalse();
        passed(BUILD, "release");
        assertThat(context(second).superseded()).isTrue();
    }

    @Test
    void runsThatStartInTheSameSecondAreOrderedByTheirNumericRunId() throws Exception {
        Run first = run(BUILD, "main", "FAILED", "999", at(0));
        fail(first, group, task);
        // Larger as a number, smaller as a text.
        run(BUILD, "main", "SUCCESS", "1000", at(0));
        assertThat(context(first).superseded()).isTrue();
        ciStatus(task).andExpect(jsonPath("$.state").value("FIXED"));
    }

    @Test
    void anUnknownWorkflowNeitherSupersedesNorProvesRecovery() throws Exception {
        Run run = failed(null, "main", group, task);
        passed(null, "main");
        passed(BUILD, "main");
        assertThat(context(run).superseded()).isFalse();
        ciStatus(task).andExpect(jsonPath("$.state").value("FAILING"));
    }

    @Test
    void aSavedFixIsReportedUntilATaskFailsAgainAfterIt() throws Exception {
        Run known = failed(BUILD, "main", group, UUID.randomUUID());
        save(known, FIX);
        Run next = failed(BUILD, "main", group, task);
        // Runs are timed in the future of this test, so the fix is older than each run made above.
        jdbc.update("UPDATE ci_failure_resolutions SET confirmed_at=?", Timestamp.from(at(runs)));
        assertThat(context(next).teamFixFailureId()).isEqualTo(known.failure());
        assertThat(context(next).teamFixFailed()).isFalse();
        runs++;
        Run again = failed(BUILD, "main", group, task);
        assertThat(context(again).teamFixFailed()).isFalse();
        Run third = failed(BUILD, "main", group, task);
        assertThat(context(third).teamFixFailed()).isTrue();
        assertThat(context(third).teamFixFailureId()).isEqualTo(known.failure());
    }

    @Test
    void aRepetitionNeedsTheSameGroupAndNoPassInBetween() {
        failed(BUILD, "main", group, task);
        Run same = failed(BUILD, "main", group, task);
        assertThat(context(same).repeated()).isTrue();
        Run otherGroup = failed(BUILD, "main", group(), task);
        assertThat(context(otherGroup).repeated()).isFalse();
        failed(BUILD, "main", group, task);
        passed(BUILD, "main");
        Run afterPass = failed(BUILD, "main", group, task);
        assertThat(context(afterPass).repeated()).isFalse();
        // One task of two has not failed before, so its people have not heard of it.
        Run shared = failed(BUILD, "main", group, task);
        link(shared, UUID.randomUUID());
        assertThat(context(shared).repeated()).isFalse();
    }

    @Test
    void statusFollowsTheRunsOfTheWorkflowAndAsksOnceAfterRecovery() throws Exception {
        ciStatus(task).andExpect(jsonPath("$.state").value("NONE")).andExpect(jsonPath("$.askToSave").value(false));
        Run run = failed(BUILD, "feature", group, task);
        ciStatus(task).andExpect(jsonPath("$.state").value("FAILING")).andExpect(jsonPath("$.failureId").value(run.failure().toString()))
                .andExpect(jsonPath("$.pipelineId").value(run.pipeline().toString())).andExpect(jsonPath("$.label").isNotEmpty())
                .andExpect(jsonPath("$.repositoryName").value("acme/api")).andExpect(jsonPath("$.branch").value("feature"))
                .andExpect(jsonPath("$.runId").value(run.runId())).andExpect(jsonPath("$.runAttempt").value(1))
                .andExpect(jsonPath("$.failedAt").isNotEmpty()).andExpect(jsonPath("$.fixedAt").isEmpty())
                .andExpect(jsonPath("$.askToSave").value(false));
        passed(LINT, "feature");
        passed(BUILD, "main");
        ciStatus(task).andExpect(jsonPath("$.state").value("FAILING"));

        // A pass on another branch counts when its commit belongs to the task.
        Run merged = passed(BUILD, "main");
        commitOf(merged, task);
        ciStatus(task).andExpect(jsonPath("$.state").value("FIXED")).andExpect(jsonPath("$.fixedAt").isNotEmpty())
                .andExpect(jsonPath("$.fixedCommitSha").value(merged.sha()))
                .andExpect(jsonPath("$.fixedRunUrl").value("https://github.com/acme/api/actions/runs/" + merged.runId() + "/attempts/1"))
                .andExpect(jsonPath("$.askToSave").value(true));

        for (int time = 0; time < 2; time++) {
            send(member, post(api() + "/failures/" + run.failure() + "/fix-prompt/dismissal"))
                    .andExpect(status().isNoContent());
        }
        ciStatus(task).andExpect(jsonPath("$.askToSave").value(false));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_fix_prompt_dismissals", Integer.class)).isOne();
    }

    @Test
    void noQuestionWhenTheTeamHasAFixOrTheFailureHasNoGroup() throws Exception {
        Run run = failed(BUILD, "main", group, task);
        Run alone = failed(LINT, "main", null, UUID.randomUUID());
        save(run, FIX);
        passed(BUILD, "main");
        passed(LINT, "main");
        ciStatus(task).andExpect(jsonPath("$.state").value("FIXED")).andExpect(jsonPath("$.askToSave").value(false));
        ciStatus(alone.task()).andExpect(jsonPath("$.state").value("FIXED")).andExpect(jsonPath("$.askToSave").value(false));
    }

    @Test
    void anOutsiderLearnsNothing() throws Exception {
        Run run = failed(BUILD, "main", group, task);
        for (var request : new MockHttpServletRequestBuilder[] {get(api() + "/tasks/" + task + "/ci-status"),
                get(api() + "/boards/" + board + "/failure-groups"),
                post(api() + "/failures/" + run.failure() + "/fix-prompt/dismissal")}) {
            send(outsider, request).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
        }
        send(member, post(api() + "/failures/" + UUID.randomUUID() + "/fix-prompt/dismissal"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CI_FAILURE_NOT_FOUND"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci_fix_prompt_dismissals", Integer.class)).isZero();
    }

    @Test
    void aFixIsVerifiedByAMatchingPassOnly() throws Exception {
        Run run = failed(BUILD, "main", group, task);
        save(run, FIX).andExpect(jsonPath("$.verified").value(false));
        passed(LINT, "main");
        passed(BUILD, "other");
        fix(run).andExpect(jsonPath("$.fix.verified").value(false));
        passed(BUILD, "main");
        fix(run).andExpect(jsonPath("$.fix.verified").value(true));
    }

    @Test
    void savingAfterRecoveryStoresTheProofAndANewTextWhileCiFailsAgainIsNotVerified() throws Exception {
        Run run = failed(BUILD, "main", group, task);
        passed(BUILD, "main");
        save(run, FIX).andExpect(jsonPath("$.verified").value(true));
        assertThat(jdbc.queryForObject("SELECT verified_at IS NOT NULL FROM ci_failure_resolutions", Boolean.class)).isTrue();

        Run again = failed(BUILD, "main", group, task);
        jdbc.update("UPDATE ci_pipelines SET finished_at=now() WHERE id=?", again.pipeline());
        int version = jdbc.queryForObject("SELECT version FROM ci_failure_resolutions", Integer.class);
        send(member, put(api() + "/failures/" + again.failure() + "/resolution").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("summary", FIX + " Clear the cache too.", "version", version))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verified").value(false));
    }

    @Test
    void aBoardListsEachGroupOnceWithItsRunsTasksAndState() throws Exception {
        UUID second = UUID.randomUUID();
        failed(BUILD, "main", group, task);
        failed(BUILD, "main", group, second);
        Run latest = failed(BUILD, "main", group, task);
        Run alone = failed(LINT, "topic", null, null);
        Run fixedRun = failed(31L, "main", group(), task);
        passed(31L, "main");
        save(latest, FIX);
        // Another board and a disconnected repository are not part of the list.
        UUID elsewhere = repository("acme/web", UUID.randomUUID());
        Run foreign = run(BUILD, "main", "FAILED", "900", at(50), elsewhere);
        fail(foreign, null, task);

        groups("").andExpect(jsonPath("$.repositoryCount").value(1)).andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].failureId").value(alone.failure().toString()))
                .andExpect(jsonPath("$.items[0].groupId").isEmpty()).andExpect(jsonPath("$.items[0].count").value(1))
                .andExpect(jsonPath("$.items[0].taskIds").isEmpty()).andExpect(jsonPath("$.items[0].hasTeamFix").value(false))
                .andExpect(jsonPath("$.items[1].groupId").value(group.toString()))
                .andExpect(jsonPath("$.items[1].failureId").value(latest.failure().toString()))
                .andExpect(jsonPath("$.items[1].pipelineId").value(latest.pipeline().toString()))
                .andExpect(jsonPath("$.items[1].count").value(3)).andExpect(jsonPath("$.items[1].taskIds.length()").value(2))
                .andExpect(jsonPath("$.items[1].taskIds[0]").value(task.toString()))
                .andExpect(jsonPath("$.items[1].hasTeamFix").value(true)).andExpect(jsonPath("$.items[1].label").isNotEmpty())
                .andExpect(jsonPath("$.items[1].repositoryName").value("acme/api"))
                .andExpect(jsonPath("$.items[1].branch").value("main")).andExpect(jsonPath("$.items[1].fixedAt").isEmpty())
                .andExpect(jsonPath("$.items[1].runUrl").value("https://github.com/acme/api/actions/runs/" + latest.runId() + "/attempts/1"));
        groups("?size=1").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.hasMore").value(true));
        groups("?size=1&page=1").andExpect(jsonPath("$.items[0].groupId").value(group.toString()))
                .andExpect(jsonPath("$.hasMore").value(false));
        groups("?state=FIXED").andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].failureId").value(fixedRun.failure().toString()))
                .andExpect(jsonPath("$.items[0].fixedAt").isNotEmpty());
        // Fixed once every run of the group has passed.
        passed(BUILD, "main");
        groups("?state=FIXED").andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void aBoardWithoutARepositoryAndInvalidFiltersAreAnswered() throws Exception {
        send(member, get(api() + "/boards/" + UUID.randomUUID() + "/failure-groups")).andExpect(status().isOk())
                .andExpect(jsonPath("$.repositoryCount").value(0)).andExpect(jsonPath("$.items").isEmpty());
        for (String query : new String[] {"?state=OTHER", "?page=-1", "?size=0", "?size=51", "?page=x"}) {
            send(member, get(api() + "/boards/" + board + "/failure-groups" + query)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void theTabAndTheAnalysisNameTheSameRunWhenTwoWorkflowsFail() throws Exception {
        // One push: the workflow that started first finishes last.
        Run slow = fail(run(BUILD, "main", "FAILED", "700", at(1)), null, task);
        jdbc.update("UPDATE ci_pipelines SET finished_at=? WHERE id=?", Timestamp.from(at(9)), slow.pipeline());
        fail(run(LINT, "main", "FAILED", "701", at(2)), null, task);

        assertSameRun();
    }

    @Test
    void theTabAndTheAnalysisNameTheSameRunWhenTheLaterWorkflowPasses() throws Exception {
        Run stillFailing = failed(BUILD, "main", group, task);
        failed(LINT, "main", group(), task);
        passed(LINT, "main");

        ciStatus(task).andExpect(jsonPath("$.pipelineId").value(stillFailing.pipeline().toString()));
        assertSameRun();
    }

    private void assertSameRun() throws Exception {
        var analysed = gitCi.findLatestFailedAttemptForTask(workspace, task).orElseThrow();
        ciStatus(task).andExpect(jsonPath("$.pipelineId").value(analysed.pipelineId().toString()));
    }

    @Test
    void aRunFromBeforeTheWorkflowWasStoredDoesNotKeepItsGroupFailing() throws Exception {
        failed(null, "main", group, task);
        groups("?state=FIXED").andExpect(jsonPath("$.items").isEmpty());
        failed(BUILD, "main", group, task);
        passed(BUILD, "main");
        groups("?state=FIXED").andExpect(jsonPath("$.items[0].groupId").value(group.toString()))
                .andExpect(jsonPath("$.items[0].count").value(2)).andExpect(jsonPath("$.items[0].fixedAt").isNotEmpty());
        // A newer run that cannot be proven fixed counts again.
        failed(null, "main", group, task);
        groups("?state=FIXED").andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void theLatestFailureOfEachBranchDecidesTheStateOfAGroup() throws Exception {
        failed(BUILD, "one", group, task);
        failed(BUILD, "two", group, UUID.randomUUID());
        passed(BUILD, "one");
        groups("?state=FIXED").andExpect(jsonPath("$.items").isEmpty());
        passed(BUILD, "two");
        groups("?state=FIXED").andExpect(jsonPath("$.items.length()").value(1));
    }

    private record Run(UUID pipeline, UUID failure, String runId, String sha, UUID task) { }

    private static Instant at(int minute) {
        return Instant.parse("2026-12-01T10:00:00Z").plusSeconds(minute * 60L);
    }

    private Run run(Long workflow, String branch, String status, String runId, Instant started) {
        return run(workflow, branch, status, runId, started, repository);
    }

    private Run run(Long workflow, String branch, String status, String runId, Instant started, UUID in) {
        String sha = "%040x".formatted(Long.parseLong(runId));
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,commit_sha,branch,status,workflow_id,started_at,finished_at)
                VALUES (?,?,?,?,?,?,?,?) RETURNING id
                """, UUID.class, in, runId, sha, branch, status, workflow, Timestamp.from(started),
                Timestamp.from(started));
        return new Run(pipeline, null, runId, sha, null);
    }

    private Run passed(Long workflow, String branch) {
        int number = ++runs;
        return run(workflow, branch, "SUCCESS", String.valueOf(1000 + number), at(number));
    }

    private Run failed(Long workflow, String branch, UUID inGroup, UUID linked) {
        int number = ++runs;
        return fail(run(workflow, branch, "FAILED", String.valueOf(1000 + number), at(number)), inGroup, linked);
    }

    private Run fail(Run run, UUID inGroup, UUID linked) {
        UUID failure = jdbc.queryForObject("""
                INSERT INTO ci_failures(pipeline_id,failure_key,stage_name,job_name,log_status,normalized_hash,
                    normalization_version,cluster_id,match_method,assigned_at,raw_log_snippet,log_expires_at,created_at)
                SELECT ?,'workflow-run','workflow','aggregate','EXPIRED',?,1,c,CASE WHEN c IS NOT NULL THEN 'STACK_HASH' END,
                    CASE WHEN c IS NOT NULL THEN now() END,NULL,NULL,
                    (SELECT finished_at FROM ci_pipelines WHERE id=?)
                FROM (SELECT CAST(? AS uuid) AS c) wanted RETURNING id
                """, UUID.class, run.pipeline(), "a".repeat(64), run.pipeline(), inGroup);
        Run failed = new Run(run.pipeline(), failure, run.runId(), run.sha(), linked);
        if (linked != null) link(failed, linked);
        return failed;
    }

    private void link(Run run, UUID linked) {
        jdbc.update("INSERT INTO ci_failed_task_links(pipeline_id,task_id) VALUES (?,?)", run.pipeline(), linked);
    }

    private void commitOf(Run run, UUID linked) {
        UUID commit = jdbc.queryForObject("""
                INSERT INTO git_commits(repository_id,sha,message,author_name,committed_at)
                VALUES (?,?,'fix','dev',now()) RETURNING id
                """, UUID.class, repository, run.sha());
        jdbc.update("INSERT INTO git_commit_task_links(commit_id,task_id,source_kind) VALUES (?,?,'MESSAGE')", commit, linked);
    }

    private CiFailureContext context(Run run) {
        return gitCi.findFailureContext(workspace, run.pipeline()).orElseThrow();
    }

    private String api() {
        return "/api/v1/gitci/workspaces/" + workspace;
    }

    private ResultActions ciStatus(UUID of) throws Exception {
        return send(member, get(api() + "/tasks/" + of + "/ci-status")).andExpect(status().isOk());
    }

    private ResultActions groups(String query) throws Exception {
        return send(member, get(api() + "/boards/" + board + "/failure-groups" + query)).andExpect(status().isOk());
    }

    private ResultActions fix(Run run) throws Exception {
        return send(member, get(api() + "/failures/" + run.failure() + "/resolution")).andExpect(status().isOk());
    }

    private ResultActions save(Run run, String text) throws Exception {
        return send(member, put(api() + "/failures/" + run.failure() + "/resolution")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("summary", text))))
                .andExpect(status().isOk());
    }

    private ResultActions send(UUID actor, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateAccessToken(actor, actor + "@devflow.test")));
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'test-hash','User')", id, id + "@devflow.test");
        return id;
    }

    private UUID repository(String name, UUID onBoard) {
        return jdbc.queryForObject("""
                INSERT INTO repositories(workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref,board_id)
                VALUES (?,'GITHUB',?,?,?,'test:team',?) RETURNING id
                """, UUID.class, workspace, UUID.randomUUID().toString(), name, "https://github.com/" + name, onBoard);
    }

    private UUID group() {
        return jdbc.queryForObject("INSERT INTO ci_failure_clusters(repository_id) VALUES (?) RETURNING id", UUID.class,
                repository);
    }
}
