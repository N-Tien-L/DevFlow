package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThan;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = {
        "devflow.gitci.resolutions.enabled=true",
        "devflow.gitci.clustering.enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.gitci.ci.retention-enabled=false"
})
class CiFailureResolutionIntegrationTest extends SharedPostgresDatabase {
    static final Database DB = newPostgresDatabase();
    private static final String TEXT = "Set Java 21 in setup-java of the workflow.";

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
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactions;
    @Autowired CiFailureResolutionController controller;
    @MockitoSpyBean CiFailureResolutionStore store;
    private UUID owner;
    private UUID admin;
    private UUID member;
    private UUID colleague;
    private UUID outsider;
    private UUID workspace;
    private UUID repository;
    private UUID cluster;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM repositories");
        owner = user();
        admin = user();
        member = user();
        colleague = user();
        outsider = user();
        workspace = workspace(owner);
        join(admin, "ADMIN");
        join(member, "MEMBER");
        join(colleague, "MEMBER");
        repository = repository(workspace, "acme/api");
        cluster = cluster(repository);
    }

    @Test
    void aMemberSavesAFixThatIsUsableAtOnceAndAnyMemberUpdatesIt() throws Exception {
        UUID failure = failure(repository, cluster, "101");
        read(member, failure).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.grouped").value(true))
                .andExpect(jsonPath("$.fix").isEmpty());

        send(member, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                Map.of("sign", " Build stops at setup ", "cause", "Old JDK", "summary", "  " + TEXT + "\n",
                        "reference", "https://github.com/acme/api/pull/7"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failureId").value(failure.toString()))
                .andExpect(jsonPath("$.sign").value("Build stops at setup")).andExpect(jsonPath("$.cause").value("Old JDK"))
                .andExpect(jsonPath("$.summary").value(TEXT))
                .andExpect(jsonPath("$.reference").value("https://github.com/acme/api/pull/7"))
                .andExpect(jsonPath("$.version").isNumber()).andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.confirmedBy").value(member.toString()))
                .andExpect(jsonPath("$.confirmedAt").isNotEmpty()).andExpect(jsonPath("$.canDelete").value(true))
                .andExpect(jsonPath("$.source.repositoryName").value("acme/api"))
                .andExpect(jsonPath("$.source.runId").value("101"))
                .andExpect(jsonPath("$.source.url").value("https://github.com/acme/api/actions/runs/101/attempts/1"));

        // Another run of the group shows it, and another member replaces it without any approval.
        UUID next = failure(repository, cluster, "102");
        read(colleague, next).andExpect(jsonPath("$.fix.summary").value(TEXT))
                .andExpect(jsonPath("$.fix.failureId").value(failure.toString()))
                .andExpect(jsonPath("$.fix.canDelete").value(false));
        int first = version(failure);
        confirm(colleague, next, TEXT + " Then run it again.", first).andExpect(status().isOk())
                .andExpect(jsonPath("$.failureId").value(failure.toString()))
                .andExpect(jsonPath("$.version").value(greaterThan(first)))
                .andExpect(jsonPath("$.confirmedBy").value(colleague.toString())).andExpect(jsonPath("$.sign").isEmpty());
        assertThat(texts()).isEqualTo(1);
        // The answer was lost, so the same request arrives again.
        confirm(colleague, next, TEXT + " Then run it again.", first).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(version(failure)));
    }

    @Test
    void refusesOldVersionsAndUnusableInput() throws Exception {
        UUID failure = failure(repository, cluster, "102");
        refused(confirm(member, failure, TEXT, 0), 409, "CI_RESOLUTION_CHANGED");
        assertThat(texts()).isZero();
        confirm(member, failure, TEXT, null).andExpect(status().isOk());
        int current = version(failure);
        for (Integer version : new Integer[] {null, current - 1, current + 1}) {
            refused(confirm(colleague, failure, "Another text than before.", version), 409, "CI_RESOLUTION_CHANGED");
            refused(withdraw(member, failure, version), 409, "CI_RESOLUTION_CHANGED");
        }
        for (String text : new String[] {null, "", "   ", "too short", "x".repeat(1_001), "password=canary-value"}) {
            refused(confirm(member, failure, text, current), 400, "VALIDATION_FAILED");
        }
        for (var field : Map.of("sign", 201, "cause", 501, "reference", 201).entrySet()) {
            refused(send(member, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                    Map.of("summary", TEXT, "version", current, field.getKey(), "x ".repeat(field.getValue()))))),
                    400, "VALIDATION_FAILED");
        }
        refused(confirm(member, failure, TEXT, -1), 400, "VALIDATION_FAILED");
        refused(send(member, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content("{broken")), 400,
                "INVALID_REQUEST");
        assertThat(stored(failure)).isEqualTo(TEXT + "|" + current);

        UUID alone = failure(repository, null, "103");
        read(member, alone).andExpect(status().isOk()).andExpect(jsonPath("$.grouped").value(false));
        refused(confirm(member, alone, TEXT, null), 409, "CI_FAILURE_NOT_GROUPED");
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void secretsReachNeitherTheDatabaseNorTheAnswerNorTheLog(CapturedOutput output) throws Exception {
        UUID failure = failure(repository, cluster, "104");
        String token = "ghp_" + "a1B2c3D4e5".repeat(4);
        String answer = send(member, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(Map.of("sign", "password=canary-sign", "cause", "Leaked " + token,
                        "summary", TEXT + " " + token + "\npassword=canary-value", "reference", token))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(answer).contains("[redacted]").doesNotContain(token, "canary-value", "canary-sign");
        String row = jdbc.queryForObject(
                "SELECT concat_ws('|',sign,cause,summary,reference) FROM ci_failure_resolutions", String.class);
        assertThat(row).contains("[redacted]").doesNotContain(token, "canary-value", "canary-sign");
        assertThat(output.getAll()).contains("AUDIT gitci.resolution.confirm").doesNotContain(token, "canary-value", TEXT);
    }

    @Test
    void onlyTheAuthorAnOwnerOrAnAdminDeletesAndNoOlderTextComesBack() throws Exception {
        UUID failure = failure(repository, cluster, "105");
        confirm(member, failure, TEXT, null).andExpect(status().isOk());
        int current = version(failure);
        refused(withdraw(colleague, failure, current), 403, "CI_RESOLUTION_NOT_YOURS");
        assertThat(texts()).isEqualTo(1);
        // A text of another run that was saved before there was one fix per group.
        write(failure(repository, cluster, "106"), 5);
        withdraw(admin, failure, current).andExpect(status().isNoContent());
        assertThat(texts()).isZero();
        read(member, failure).andExpect(jsonPath("$.fix").isEmpty());
        withdraw(admin, failure, current).andExpect(status().isNoContent());

        confirm(member, failure, TEXT, null).andExpect(status().isOk());
        withdraw(member, failure, version(failure)).andExpect(status().isNoContent());
        confirm(member, failure, TEXT, null).andExpect(status().isOk());
        withdraw(owner, failure, version(failure)).andExpect(status().isNoContent());
        assertThat(texts()).isZero();
    }

    @Test
    void theLatestOfSeveralOlderTextsIsTheCurrentOne() throws Exception {
        UUID older = failure(repository, cluster, "201");
        UUID newer = failure(repository, cluster, "202");
        write(newer, 500);
        write(older, 100);
        read(member, older).andExpect(jsonPath("$.fix.failureId").value(newer.toString()));
    }

    /** The first save holds the lock of the group, so the second one must wait for it and then see it. */
    @Test
    void aSaveWaitsForTheLockOfTheGroupAndThenSeesTheOtherText() throws Exception {
        UUID failure = failure(repository, cluster, "110");
        UUID other = failure(repository, cluster, "111");
        try (var caller = Executors.newSingleThreadExecutor()) {
            var second = new TransactionTemplate(transactions).execute(status -> {
                jdbc.queryForList("SELECT 1 FROM ci_failure_clusters WHERE id=? FOR UPDATE", cluster);
                var sent = caller.submit(() -> confirm(admin, other, TEXT, null).andReturn().getResponse().getStatus());
                await().pollInSameThread().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(20))
                        .until(() -> sent.isDone() || waitsForThisTransaction());
                write(failure, 5);
                return sent;
            });
            assertThat(second.get()).isEqualTo(409);
        }
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void twoFirstTextsOfAGroupAtOnceLeaveOne() throws Exception {
        UUID failure = failure(repository, cluster, "106");
        UUID other = failure(repository, cluster, "107");
        var codes = new ArrayList<Integer>();
        try (var callers = Executors.newFixedThreadPool(2)) {
            Callable<Integer> one = () -> confirm(member, failure, "The first of two texts.", null).andReturn()
                    .getResponse().getStatus();
            Callable<Integer> two = () -> confirm(admin, other, "The second of two texts.", null).andReturn()
                    .getResponse().getStatus();
            for (var answer : callers.invokeAll(List.of(one, two))) codes.add(answer.get());
        }
        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void nothingLeavesTheWorkspace() throws Exception {
        UUID foreign = workspace(outsider);
        UUID foreignRepository = repository(foreign, "other/api");
        UUID theirs = failure(foreignRepository, cluster(foreignRepository), "301");
        UUID ours = failure(repository, cluster, "301");
        confirm(member, ours, TEXT, null).andExpect(status().isOk());

        String answer = send(outsider, get(path(foreign, theirs))).andExpect(status().isOk())
                .andExpect(jsonPath("$.fix").isEmpty()).andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain(TEXT);

        String unknown = refused(read(member, UUID.randomUUID()), 404, "CI_FAILURE_NOT_FOUND");
        assertThat(refused(read(member, theirs), 404, "CI_FAILURE_NOT_FOUND")).isEqualTo(unknown);
        refused(confirm(member, theirs, TEXT, null), 404, "CI_FAILURE_NOT_FOUND");
        refused(withdraw(owner, theirs, 0), 404, "CI_FAILURE_NOT_FOUND");
        for (UUID failure : List.of(ours, UUID.randomUUID())) {
            refused(read(outsider, failure), 404, "WORKSPACE_NOT_FOUND");
            refused(confirm(outsider, failure, TEXT, null), 404, "WORKSPACE_NOT_FOUND");
            refused(withdraw(outsider, failure, version(ours)), 404, "WORKSPACE_NOT_FOUND");
        }
        mvc.perform(get(path(ours))).andExpect(status().isUnauthorized());
        assertThat(stored(ours)).startsWith(TEXT + "|");
    }

    @Test
    void aWriterIsStoppedAfterTwentyWritesAndCanStillRead() throws Exception {
        UUID failure = failure(repository, cluster, "401");
        for (int sent = 0; sent < 20; sent++) withdraw(member, failure, null).andExpect(status().isNoContent());
        refused(confirm(member, failure, TEXT, null).andExpect(header().exists("Retry-After")), 429, "RATE_LIMIT_EXCEEDED");
        assertThat(texts()).isZero();
        read(member, failure).andExpect(status().isOk());
        confirm(colleague, failure, TEXT, null).andExpect(status().isOk());
    }

    @Test
    void withTheFlagOffNothingIsReadOrStored() throws Exception {
        UUID failure = failure(repository, cluster, "601");
        ReflectionTestUtils.setField(controller, "enabled", false);
        try {
            read(owner, failure).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.grouped").value(false)).andExpect(jsonPath("$.fix").isEmpty());
            // The flag is asked before the input, and after the membership.
            for (String text : List.of(TEXT, "short")) {
                refused(confirm(member, failure, text, null), 404, "CI_RESOLUTIONS_DISABLED");
            }
            refused(withdraw(member, failure, 0), 404, "CI_RESOLUTIONS_DISABLED");
            refused(confirm(outsider, failure, TEXT, null), 404, "WORKSPACE_NOT_FOUND");
        } finally {
            ReflectionTestUtils.setField(controller, "enabled", true);
        }
        verify(store, never()).view(any(), any(), any());
        assertThat(texts()).isZero();
    }

    @Test
    void aDeletedAccountLeavesItsTextWithoutTheName() throws Exception {
        UUID byAdmin = failure(repository, cluster, "702");
        confirm(admin, byAdmin, TEXT, null).andExpect(status().isOk());

        inTransaction(() -> events.publishEvent(new UserAccountDeletedEvent(admin)));

        read(member, byAdmin).andExpect(jsonPath("$.fix.summary").value(TEXT))
                .andExpect(jsonPath("$.fix.confirmedBy").isEmpty()).andExpect(jsonPath("$.fix.canDelete").value(false));
        refused(withdraw(member, byAdmin, version(byAdmin)), 403, "CI_RESOLUTION_NOT_YOURS");

        jdbc.update("DELETE FROM repositories WHERE workspace_id=?", workspace);
        assertThat(texts()).isZero();
    }

    private ResultActions read(UUID actor, UUID failure) throws Exception {
        return send(actor, get(path(failure)));
    }

    private ResultActions confirm(UUID actor, UUID failure, String text, Integer version) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("summary", text);
        if (version != null) body.put("version", version);
        return send(actor, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions withdraw(UUID actor, UUID failure, Integer version) throws Exception {
        return send(actor, delete(path(failure) + (version == null ? "" : "?version=" + version)));
    }

    private ResultActions send(UUID actor, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateAccessToken(actor, actor + "@devflow.test")));
    }

    /** @return the detail of the problem */
    private String refused(ResultActions answer, int status, String code) throws Exception {
        var response = answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_PROBLEM_JSON_VALUE)).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("canary-value", "outbox", TEXT);
        return json.readTree(response.getContentAsString()).path("detail").asText();
    }

    private String path(UUID failure) {
        return path(workspace, failure);
    }

    private static String path(UUID workspace, UUID failure) {
        return "/api/v1/gitci/workspaces/" + workspace + "/failures/" + failure + "/resolution";
    }

    private void inTransaction(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> work.run());
    }

    private int texts() {
        return jdbc.queryForObject("SELECT count(*) FROM ci_failure_resolutions", Integer.class);
    }

    private String stored(UUID failure) {
        return jdbc.queryForObject("SELECT summary||'|'||version FROM ci_failure_resolutions WHERE failure_id=?",
                String.class, failure);
    }

    private int version(UUID failure) {
        return jdbc.queryForObject("SELECT version FROM ci_failure_resolutions WHERE failure_id=?", Integer.class, failure);
    }

    private boolean waitsForThisTransaction() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pg_backend_pid()=ANY(pg_blocking_pids(pid)))", Boolean.class));
    }

    private void write(UUID failure, int second) {
        jdbc.update("""
                INSERT INTO ci_failure_resolutions(failure_id,summary,confirmed_by,confirmed_at)
                VALUES (?,'An older text of the group.',?,to_timestamp(?))
                """, failure, member, second);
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

    private void join(UUID user, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,?)", workspace, user, role);
    }

    private UUID repository(UUID workspaceId, String name) {
        return jdbc.queryForObject("""
                INSERT INTO repositories(workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref)
                VALUES (?,'GITHUB',?,?,?,'test:resolutions') RETURNING id
                """, UUID.class, workspaceId, UUID.randomUUID().toString(), name, "https://github.com/" + name);
    }

    private UUID cluster(UUID repositoryId) {
        return jdbc.queryForObject("INSERT INTO ci_failure_clusters(repository_id) VALUES (?) RETURNING id", UUID.class,
                repositoryId);
    }

    /** Every failure has the same hash, so only the group and the workspace keep them apart. */
    private UUID failure(UUID repositoryId, UUID clusterId, String runId) {
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id,pipeline_id,commit_sha,branch,status,finished_at)
                VALUES (?,?,?,'main','FAILED',to_timestamp(CAST(? AS integer))) RETURNING id
                """, UUID.class, repositoryId, runId, "c".repeat(40), runId);
        return jdbc.queryForObject("""
                INSERT INTO ci_failures(pipeline_id,failure_key,stage_name,job_name,log_status,normalized_hash,
                    normalization_version,cluster_id,match_method,assigned_at)
                SELECT ?,'workflow-run','test','test','EXPIRED',?,1,c,CASE WHEN c IS NOT NULL THEN 'STACK_HASH' END,
                    CASE WHEN c IS NOT NULL THEN now() END FROM (SELECT CAST(? AS uuid) AS c) wanted RETURNING id
                """, UUID.class, pipeline, "a".repeat(64), clusterId);
    }
}
