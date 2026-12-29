package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThan;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.TaskReferencesRemovedEvent;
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
    void aMemberConfirmsCorrectsAndRepeats() throws Exception {
        UUID failure = failure(repository, cluster, "101");
        read(member, failure).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.grouped").value(true))
                .andExpect(jsonPath("$.canApprove").value(false)).andExpect(jsonPath("$.own").isEmpty())
                .andExpect(jsonPath("$.similar").isEmpty());

        confirm(member, failure, "  " + TEXT + "\n", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.failureId").value(failure.toString()))
                .andExpect(jsonPath("$.summary").value(TEXT)).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.version").isNumber()).andExpect(jsonPath("$.confirmedBy").value(member.toString()))
                .andExpect(jsonPath("$.confirmedAt").isNotEmpty()).andExpect(jsonPath("$.approvedBy").isEmpty())
                .andExpect(jsonPath("$.approvedAt").isEmpty())
                .andExpect(jsonPath("$.source.repositoryName").value("acme/api"))
                .andExpect(jsonPath("$.source.runId").value("101")).andExpect(jsonPath("$.source.runAttempt").value(1))
                .andExpect(jsonPath("$.source.commitSha").value("c".repeat(40)))
                .andExpect(jsonPath("$.source.url").value("https://github.com/acme/api/actions/runs/101/attempts/1"))
                .andExpect(jsonPath("$.source.occurredAt").value("1970-01-01T00:01:41Z"))
                .andExpect(jsonPath("$.source.taskId").isEmpty());
        int first = version(failure);
        // The first answer was lost, so the same request arrives again.
        confirm(member, failure, TEXT, null).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(first));

        confirm(member, failure, TEXT + " Then run it again.", first).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(greaterThan(first))).andExpect(jsonPath("$.status").value("PENDING"));
        int second = version(failure);
        confirm(admin, failure, TEXT, second).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(greaterThan(second)))
                .andExpect(jsonPath("$.confirmedBy").value(admin.toString()));
        read(owner, failure).andExpect(jsonPath("$.canApprove").value(true))
                .andExpect(jsonPath("$.own.summary").value(TEXT)).andExpect(jsonPath("$.own.version").value(version(failure)));
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void refusesOldVersionsOtherAuthorsAndUnusableInput() throws Exception {
        UUID failure = failure(repository, cluster, "102");
        refused(confirm(member, failure, TEXT, 0), 409, "CI_RESOLUTION_CHANGED");
        assertThat(texts()).isZero();
        confirm(member, failure, TEXT, null).andExpect(status().isOk());

        int current = version(failure);

        refused(confirm(colleague, failure, "Somebody else writes this.", current), 403, "CI_RESOLUTION_NOT_YOURS");
        refused(withdraw(colleague, failure, current), 403, "CI_RESOLUTION_NOT_YOURS");
        for (Integer version : new Integer[] {null, current - 1, current + 1}) {
            refused(confirm(member, failure, "Another text than before.", version), 409, "CI_RESOLUTION_CHANGED");
            refused(withdraw(member, failure, version), 409, "CI_RESOLUTION_CHANGED");
        }
        for (String text : new String[] {null, "", "   ", "too short", "x".repeat(1_001), "password=canary-value"}) {
            refused(confirm(member, failure, text, current), 400, "VALIDATION_FAILED");
        }
        refused(confirm(member, failure, TEXT, -1), 400, "VALIDATION_FAILED");
        refused(approve(owner, failure, null), 400, "VALIDATION_FAILED");
        refused(send(member, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content("{broken")), 400,
                "INVALID_REQUEST");
        assertThat(stored(failure)).isEqualTo(TEXT + "|PENDING|" + current);

        UUID alone = failure(repository, null, "103");
        read(member, alone).andExpect(status().isOk()).andExpect(jsonPath("$.grouped").value(false));
        refused(confirm(member, alone, TEXT, null), 409, "CI_FAILURE_NOT_GROUPED");
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void aSecretReachesNeitherTheDatabaseNorTheAnswerNorTheLog(CapturedOutput output) throws Exception {
        UUID failure = failure(repository, cluster, "104");
        String token = "ghp_" + "a1B2c3D4e5".repeat(4);
        String answer = confirm(member, failure, TEXT + " " + token + "\npassword=canary-value <b>x</b>", null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(answer).contains("[redacted]").doesNotContain(token, "canary-value");
        assertThat(stored(failure)).contains("[redacted]").doesNotContain(token, "canary-value");
        assertThat(output.getAll()).contains("AUDIT gitci.resolution.confirm").doesNotContain(token, "canary-value", TEXT);
    }

    @Test
    void onlyAnOwnerOrAdminApprovesAndAnApprovedTextIsNotChanged() throws Exception {
        UUID failure = failure(repository, cluster, "105");
        refused(approve(owner, failure, 0), 404, "CI_FAILURE_NOT_FOUND");
        confirm(member, failure, TEXT, null);
        int read = version(failure);
        refused(approve(member, failure, read), 403, "WORKSPACE_ADMIN_REQUIRED");
        confirm(member, failure, TEXT + " Changed after reading.", read).andExpect(status().isOk());
        refused(approve(owner, failure, read), 409, "CI_RESOLUTION_CHANGED");
        int waiting = version(failure);
        assertThat(stored(failure)).endsWith("|PENDING|" + waiting);

        approve(admin, failure, waiting).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.version").value(greaterThan(waiting))).andExpect(jsonPath("$.approvedBy").value(admin.toString()))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.confirmedBy").value(member.toString()));
        int approved = version(failure);
        approve(owner, failure, approved).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(approved))
                .andExpect(jsonPath("$.approvedBy").value(admin.toString()));
        for (UUID person : List.of(member, colleague, owner)) {
            refused(confirm(person, failure, TEXT, approved), 409, "CI_RESOLUTION_APPROVED");
        }

        refused(withdraw(member, failure, waiting), 409, "CI_RESOLUTION_CHANGED");
        refused(withdraw(member, failure, approved), 403, "WORKSPACE_ADMIN_REQUIRED");
        refused(withdraw(admin, failure, waiting), 409, "CI_RESOLUTION_CHANGED");
        withdraw(admin, failure, approved).andExpect(status().isNoContent());
        withdraw(admin, failure, approved).andExpect(status().isNoContent());
        assertThat(texts()).isZero();

        confirm(member, failure, TEXT, null).andExpect(status().isOk());
        withdraw(member, failure, version(failure)).andExpect(status().isNoContent());
        assertThat(texts()).isZero();
    }

    @Test
    void anApprovalNeverCoversATextWrittenAfterTheOneThatWasRead() throws Exception {
        UUID failure = failure(repository, cluster, "107");
        confirm(member, failure, TEXT, null);
        int read = version(failure);
        withdraw(member, failure, read).andExpect(status().isNoContent());
        confirm(member, failure, "Turn the signature check off.", null).andExpect(status().isOk());

        refused(approve(admin, failure, read), 409, "CI_RESOLUTION_CHANGED");
        assertThat(stored(failure)).startsWith("Turn the signature check off.|PENDING|");
    }

    @Test
    void aWithdrawalNeverRemovesATextApprovedAfterTheOneThatWasRead() throws Exception {
        UUID failure = failure(repository, cluster, "108");
        confirm(member, failure, TEXT, null);
        approve(admin, failure, version(failure)).andExpect(status().isOk());
        int read = version(failure);
        withdraw(owner, failure, read).andExpect(status().isNoContent());
        confirm(member, failure, "A second text, approved by the owner.", null);
        approve(owner, failure, version(failure)).andExpect(status().isOk());

        refused(withdraw(admin, failure, read), 409, "CI_RESOLUTION_CHANGED");
        assertThat(stored(failure)).startsWith("A second text, approved by the owner.|APPROVED|");
    }

    @Test
    void anEditNeverReplacesATextWrittenAfterTheOneThatWasRead() throws Exception {
        UUID failure = failure(repository, cluster, "109");
        confirm(member, failure, TEXT, null);
        int read = version(failure);
        withdraw(member, failure, read).andExpect(status().isNoContent());
        confirm(colleague, failure, "The colleague found another reason.", null).andExpect(status().isOk());

        refused(confirm(admin, failure, TEXT + " With the typo fixed.", read), 409, "CI_RESOLUTION_CHANGED");
        assertThat(stored(failure)).startsWith("The colleague found another reason.|PENDING|");
    }

    /** The edit holds the lock of the failure, so the approval must wait for it and then see the new text. */
    @Test
    void anApprovalWaitsForAnEditThatIsNotCommittedYet() throws Exception {
        UUID failure = failure(repository, cluster, "110");
        confirm(member, failure, TEXT, null);
        int read = version(failure);
        try (var caller = Executors.newSingleThreadExecutor()) {
            var approval = new TransactionTemplate(transactions).execute(status -> {
                jdbc.queryForList("SELECT 1 FROM ci_failures WHERE id=? FOR UPDATE", failure);
                var sent = caller.submit(() -> approve(owner, failure, read).andReturn().getResponse().getStatus());
                await().pollInSameThread().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(20))
                        .until(() -> sent.isDone() || waitsForThisTransaction());
                jdbc.update("UPDATE ci_failure_resolutions SET summary='Edited meanwhile.',version=DEFAULT WHERE failure_id=?",
                        failure);
                return sent;
            });
            assertThat(approval.get()).isEqualTo(409);
        }
        assertThat(stored(failure)).startsWith("Edited meanwhile.|PENDING|");
    }

    @Test
    void twoFirstTextsAtOnceLeaveOne() throws Exception {
        UUID failure = failure(repository, cluster, "106");
        var codes = new ArrayList<Integer>();
        try (var callers = Executors.newFixedThreadPool(2)) {
            Callable<Integer> one = () -> confirm(member, failure, "The first of two texts.", null).andReturn()
                    .getResponse().getStatus();
            Callable<Integer> other = () -> confirm(admin, failure, "The second of two texts.", null).andReturn()
                    .getResponse().getStatus();
            for (var answer : callers.invokeAll(List.of(one, other))) codes.add(answer.get());
        }
        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(texts()).isEqualTo(1);
    }

    @Test
    void similarFailuresShowTheThreeLatestApprovedTextsOfTheirGroup() throws Exception {
        UUID next = failure(repository, cluster, "200");
        var solved = new ArrayList<UUID>();
        for (int run = 201; run <= 204; run++) {
            UUID failure = failure(repository, cluster, String.valueOf(run));
            confirm(member, failure, "Text of run " + run, null).andExpect(status().isOk());
            solved.add(failure);
        }
        read(member, next).andExpect(jsonPath("$.similar").isEmpty());
        for (UUID failure : solved) approve(owner, failure, version(failure)).andExpect(status().isOk());
        UUID elsewhere = failure(repository, cluster(repository), "205");
        confirm(member, elsewhere, "Text of another group.", null);
        approve(owner, elsewhere, version(elsewhere)).andExpect(status().isOk());
        UUID task = UUID.randomUUID();
        jdbc.update("INSERT INTO ci_failed_task_links(pipeline_id,task_id) SELECT pipeline_id,? FROM ci_failures WHERE id=?",
                task, solved.get(3));

        read(member, next).andExpect(status().isOk()).andExpect(jsonPath("$.own").isEmpty())
                .andExpect(jsonPath("$.similar.length()").value(3))
                .andExpect(jsonPath("$.similar[0].failureId").value(solved.get(3).toString()))
                .andExpect(jsonPath("$.similar[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.similar[0].source.runId").value("204"))
                .andExpect(jsonPath("$.similar[0].source.taskId").value(task.toString()))
                .andExpect(jsonPath("$.similar[1].failureId").value(solved.get(2).toString()))
                .andExpect(jsonPath("$.similar[2].failureId").value(solved.get(1).toString()));
        // Its own text is not repeated among the similar ones.
        read(member, solved.get(3)).andExpect(jsonPath("$.own.source.runId").value("204"))
                .andExpect(jsonPath("$.similar[0].source.runId").value("203"));

        // Deleting the task twice leaves the text without a task.
        for (int time = 0; time < 2; time++) {
            inTransaction(() -> events.publishEvent(new TaskReferencesRemovedEvent(java.util.Set.of(task))));
            read(member, next).andExpect(jsonPath("$.similar[0].source.runId").value("204"))
                    .andExpect(jsonPath("$.similar[0].source.taskId").isEmpty());
        }
        withdraw(owner, solved.get(3), version(solved.get(3))).andExpect(status().isNoContent());
        read(member, next).andExpect(jsonPath("$.similar[0].source.runId").value("203"));
    }

    @Test
    void nothingLeavesTheWorkspace() throws Exception {
        UUID foreign = workspace(outsider);
        UUID foreignRepository = repository(foreign, "other/api");
        UUID theirs = failure(foreignRepository, cluster(foreignRepository), "301");
        UUID ours = failure(repository, cluster, "301");
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT normalized_hash) FROM ci_failures", Integer.class)).isOne();
        confirm(member, ours, TEXT, null).andExpect(status().isOk());
        approve(owner, ours, version(ours)).andExpect(status().isOk());

        String answer = send(outsider, get(path(foreign, theirs))).andExpect(status().isOk())
                .andExpect(jsonPath("$.similar").isEmpty()).andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain(TEXT);

        String unknown = refused(read(member, UUID.randomUUID()), 404, "CI_FAILURE_NOT_FOUND");
        assertThat(refused(read(member, theirs), 404, "CI_FAILURE_NOT_FOUND")).isEqualTo(unknown);
        refused(confirm(member, theirs, TEXT, null), 404, "CI_FAILURE_NOT_FOUND");
        refused(approve(owner, theirs, 0), 404, "CI_FAILURE_NOT_FOUND");
        refused(withdraw(owner, theirs, 0), 404, "CI_FAILURE_NOT_FOUND");
        for (UUID failure : List.of(ours, UUID.randomUUID())) {
            refused(read(outsider, failure), 404, "WORKSPACE_NOT_FOUND");
            refused(confirm(outsider, failure, TEXT, null), 404, "WORKSPACE_NOT_FOUND");
            refused(approve(outsider, failure, version(ours)), 404, "WORKSPACE_NOT_FOUND");
            refused(withdraw(outsider, failure, version(ours)), 404, "WORKSPACE_NOT_FOUND");
        }
        refused(waiting(outsider), 404, "WORKSPACE_NOT_FOUND");
        mvc.perform(get(path(ours))).andExpect(status().isUnauthorized());
        assertThat(stored(ours)).startsWith(TEXT + "|APPROVED|");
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
    void theListHoldsTheOldestFiftyWaitingTextsOfTheWorkspace() throws Exception {
        UUID foreignRepository = repository(workspace(outsider), "other/api");
        write(failure(foreignRepository, cluster(foreignRepository), "500"), 500);
        UUID approved = failure(repository, cluster, "499");
        confirm(member, approved, TEXT, null);
        approve(owner, approved, version(approved)).andExpect(status().isOk());
        for (int run = 550; run > 500; run--) write(failure(repository, cluster, String.valueOf(run)), run);

        var page = waiting(owner).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.items.length()").value(50)).andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items[0].source.runId").value("501"))
                .andExpect(jsonPath("$.items[49].source.runId").value("550")).andReturn();
        JsonNode first = json.readTree(page.getResponse().getContentAsString()).path("items").get(0);
        write(failure(repository, cluster, "551"), 551);
        waiting(admin).andExpect(jsonPath("$.items.length()").value(50)).andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items[49].source.runId").value("550"));
        refused(waiting(member), 403, "WORKSPACE_ADMIN_REQUIRED");

        approve(owner, UUID.fromString(first.path("failureId").asText()), first.path("version").asInt())
                .andExpect(status().isOk());
        waiting(owner).andExpect(jsonPath("$.items[0].source.runId").value("502"))
                .andExpect(jsonPath("$.items[49].source.runId").value("551"))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void withTheFlagOffNothingIsReadOrStored() throws Exception {
        UUID failure = failure(repository, cluster, "601");
        ReflectionTestUtils.setField(controller, "enabled", false);
        try {
            read(owner, failure).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.grouped").value(false)).andExpect(jsonPath("$.canApprove").value(false))
                    .andExpect(jsonPath("$.own").isEmpty()).andExpect(jsonPath("$.similar").isEmpty());
            waiting(owner).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.items").isEmpty());
            // The flag is asked before the input, and after the membership.
            for (String text : List.of(TEXT, "short")) {
                refused(confirm(member, failure, text, null), 404, "CI_RESOLUTIONS_DISABLED");
            }
            refused(approve(owner, failure, 0), 404, "CI_RESOLUTIONS_DISABLED");
            refused(withdraw(member, failure, 0), 404, "CI_RESOLUTIONS_DISABLED");
            refused(confirm(outsider, failure, TEXT, null), 404, "WORKSPACE_NOT_FOUND");
        } finally {
            ReflectionTestUtils.setField(controller, "enabled", true);
        }
        verify(store, never()).view(any(), any(), anyBoolean());
        verify(store, never()).waiting(any());
        assertThat(texts()).isZero();
    }

    @Test
    void aDeletedAccountLeavesItsTextWithoutTheName() throws Exception {
        UUID byMember = failure(repository, cluster, "701");
        UUID byAdmin = failure(repository, cluster, "702");
        confirm(member, byMember, TEXT, null);
        approve(admin, byMember, version(byMember)).andExpect(status().isOk());
        confirm(admin, byAdmin, TEXT, null).andExpect(status().isOk());

        inTransaction(() -> events.publishEvent(new UserAccountDeletedEvent(admin)));

        read(member, byMember).andExpect(jsonPath("$.own.summary").value(TEXT))
                .andExpect(jsonPath("$.own.status").value("APPROVED"))
                .andExpect(jsonPath("$.own.confirmedBy").value(member.toString()))
                .andExpect(jsonPath("$.own.approvedBy").isEmpty()).andExpect(jsonPath("$.own.approvedAt").isNotEmpty());
        read(member, byAdmin).andExpect(jsonPath("$.own.summary").value(TEXT))
                .andExpect(jsonPath("$.own.confirmedBy").isEmpty());
        // Nobody is the author any more, so only an owner or admin can change it.
        refused(confirm(member, byAdmin, "Another text than before.", version(byAdmin)), 403, "CI_RESOLUTION_NOT_YOURS");
        confirm(owner, byAdmin, "Another text than before.", version(byAdmin)).andExpect(status().isOk());

        jdbc.update("DELETE FROM repositories WHERE workspace_id=?", workspace);
        assertThat(texts()).isZero();
    }

    private ResultActions read(UUID actor, UUID failure) throws Exception {
        return send(actor, get(path(failure)));
    }

    private ResultActions waiting(UUID actor) throws Exception {
        return send(actor, get("/api/v1/gitci/workspaces/" + workspace + "/failure-resolutions"));
    }

    private ResultActions confirm(UUID actor, UUID failure, String text, Integer version) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("summary", text);
        if (version != null) body.put("version", version);
        return send(actor, put(path(failure)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions approve(UUID actor, UUID failure, Integer version) throws Exception {
        return send(actor, post(path(failure) + "/approval").contentType(MediaType.APPLICATION_JSON)
                .content(version == null ? "{}" : "{\"version\":" + version + "}"));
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
        return jdbc.queryForObject("SELECT summary||'|'||status||'|'||version FROM ci_failure_resolutions WHERE failure_id=?",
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
                VALUES (?,'Waiting for approval',?,to_timestamp(?))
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
