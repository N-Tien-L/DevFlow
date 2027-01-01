package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.ai.api.ChatMessageRequest;
import io.devflow.ai.api.ChatMessageResponse;
import io.devflow.ai.api.ChatMessageType;
import io.devflow.ai.internal.ChatStreamService;
import io.devflow.ai.internal.analysis.CiAnalysisEvents;
import io.devflow.ai.internal.analysis.CiAnalysisFence;
import io.devflow.ai.internal.analysis.CiAnalysisPoller;
import io.devflow.ai.internal.analysis.CiAnalysisSources;
import io.devflow.ai.internal.analysis.CiAnalysisStore;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.ai.internal.ci.CiSummaryWriter;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.fix.SuggestedFixGenerator;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.risk.RiskDataEraser;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stored CI analyses, their settings and the assistant (ci-ai-flow-redesign) on PostgreSQL 17 with Flyway and the
 * offline provider. GitCI is a mock; the poller is driven by hand with a clock that the test moves.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none",
        "devflow.ai.auto-analysis.enabled=true",
        "devflow.ai.auto-analysis.worker=false"
})
@AutoConfigureMockMvc
@Import(CiAnalysisPostgresIntegrationTest.Events.class)
@DisplayName("Stored CI analyses and assistant (PostgreSQL 17)")
class CiAnalysisPostgresIntegrationTest extends SharedPostgresDatabase {

    private static final Database POSTGRES = newDevflowDatabase();
    private static final String SHA = "a".repeat(40);
    private static final String ANALYSIS = "/api/v1/ai/tasks/{taskId}/ci-analysis";
    private static final String SETTINGS = "/api/v1/ai/workspaces/{workspaceId}/ci-analysis-settings";
    private static final String STATES = "/api/v1/ai/workspaces/{workspaceId}/ci-analysis-states";
    private static final String ACTIONS = "/api/v1/ai/tasks/{taskId}/assistant-actions";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @TestConfiguration
    static class Events {
        @Bean
        Seen seen() {
            return new Seen();
        }
    }

    /** Only what was committed arrives. */
    static class Seen {
        final List<CiAnalysisFinishedEvent> events = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void on(CiAnalysisFinishedEvent event) {
            events.add(event);
        }
    }

    static final class MovingClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-30T10:00:00Z");

        @Override public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override public Instant instant() {
            return now;
        }

        void pass(Duration duration) {
            now = now.plus(duration);
        }
    }

    private record User(UUID id, String email) {}

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private CiAnalysisStore store;
    @Autowired private CiAnalysisSources sources;
    @Autowired private CiAnalysisEvents events;
    @Autowired private CiAnalysisFence fence;
    @Autowired private AiProperties properties;
    @Autowired private CiSummaryWriter summaryWriter;
    @Autowired private RiskDataEraser eraser;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ChatStreamService chat;
    @Autowired private Seen seen;
    @MockitoSpyBean private AiChatGateway gateway;
    @MockitoBean private GitCiApi gitCi;

    private final MovingClock clock = new MovingClock();
    private CiAnalysisPoller poller;
    private User owner;
    private User member;
    private User outsider;
    private UUID workspace;
    private UUID column;
    private UUID task;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM ai_ci_analyses");
        jdbc.update("DELETE FROM ai_ci_analysis_days");
        seen.events.clear();
        clock.now = Instant.parse("2026-12-30T10:00:00Z");
        poller = new CiAnalysisPoller(store, sources,
                new SuggestedFixGenerator(gateway, properties), events, fence, properties, new SimpleMeterRegistry(),
                clock);
        owner = user("owner");
        member = user("member");
        outsider = user("outsider");
        workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, 'CI', ?, ?)", workspace,
                "ws-" + workspace, owner.id());
        join(owner, "OWNER");
        join(member, "MEMBER");
        UUID board = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Board')", board, workspace);
        column = UUID.randomUUID();
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, 'To do', 0, "
                + "'TODO')", column, board);
        task = task("Checkout button fails");
        when(gitCi.findTaskGitSummaries(any(), any()))
                .thenReturn(new TaskGitSummaryBatchResponse(workspace, List.of()));
    }

    // ------------------------------------------------------------------ start and rules

    @Test
    @DisplayName("a stored summary starts one analysis; every member reads the same text and only one call is made")
    void linkedRunIsAnalysedOnce() throws Exception {
        UUID run = failedRun(task, group(null));
        assertThat(state(run)).isEqualTo("WAITING");
        assertThat(poller.runOne()).as("not due for 45 seconds").isFalse();

        clock.pass(Duration.ofSeconds(46));
        drain();

        assertThat(state(run)).isEqualTo("READY");
        assertThat(modelCalls()).isEqualTo(1);
        assertThat(seen.events).singleElement().satisfies(event -> {
            assertThat(event.result()).isEqualTo("READY");
            assertThat(event.taskIds()).containsExactly(task);
            assertThat(event.pipelineId()).isEqualTo(run);
        });
        String first = read(task, owner).andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.shared").value(false))
                .andExpect(jsonPath("$.lastAttemptFailed").value(false))
                .andExpect(jsonPath("$.summaryMarkdown").value("- it broke"))
                .andExpect(jsonPath("$.analysis.summary").isNotEmpty())
                .andExpect(jsonPath("$.analysis.confidence").value("LOW"))
                .andReturn().getResponse().getContentAsString();
        String second = read(task, member).andReturn().getResponse().getContentAsString();
        assertThat(second).isEqualTo(first);
        assertThat(modelCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("a run without a task is skipped without a call or an event, a superseded one with an event")
    void noTaskAndSuperseded() {
        UUID unlinked = storedRun(context -> context.tasks(List.of()));
        UUID old = storedRun(context -> context.superseded(true));
        clock.pass(Duration.ofSeconds(46));
        drain();

        assertThat(reason(unlinked)).isEqualTo("NO_TASK");
        assertThat(reason(old)).isEqualTo("SUPERSEDED");
        assertThat(modelCalls()).isZero();
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).containsExactly("SUPERSEDED");
    }

    @Test
    @DisplayName("an unfinished grouping is waited for at most two minutes")
    void waitsForTheGroup() {
        UUID run = storedRun(context -> context.grouping(false));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(run)).isEqualTo("WAITING");
        assertThat(modelCalls()).isZero();

        clock.pass(Duration.ofSeconds(80));
        drain();
        assertThat(state(run)).isEqualTo("READY");
    }

    @Test
    @DisplayName("the team's fix goes first; after it failed for the task the run is analysed, and repetition is told")
    void teamFixFirst() {
        UUID group = UUID.randomUUID();
        UUID known = storedRun(context -> context.group(group).teamFix(UUID.randomUUID(), false));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(known)).isEqualTo("TEAM_FIX");
        assertThat(modelCalls()).isZero();

        UUID again = storedRun(context -> context.group(group).teamFix(UUID.randomUUID(), true).repeated(true));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(again)).isEqualTo("READY");
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result, CiAnalysisFinishedEvent::repeated)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("TEAM_FIX", false),
                        org.assertj.core.groups.Tuple.tuple("READY", true));
    }

    @Test
    @DisplayName("runs of one group share the analysis of the first, also from another task")
    void groupSharesOneAnalysis() throws Exception {
        UUID group = UUID.randomUUID();
        UUID first = failedRun(task, group(group));
        clock.pass(Duration.ofSeconds(46));
        drain();
        UUID otherTask = task("Another task");
        UUID second = failedRun(otherTask, group(group));
        clock.pass(Duration.ofSeconds(46));
        drain();

        assertThat(modelCalls()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT source_pipeline_id FROM ai_ci_analyses WHERE pipeline_id = ?",
                UUID.class, second)).isEqualTo(first);
        read(otherTask, member).andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.shared").value(true))
                .andExpect(jsonPath("$.pipelineId").value(second.toString()))
                .andExpect(jsonPath("$.analysis.summary").isNotEmpty());
        assertThat(seen.events).hasSize(2);
    }

    @Test
    @DisplayName("while the group's analysis is running, the next run waits instead of calling twice")
    void waitsForARunningGroup() {
        UUID group = UUID.randomUUID();
        UUID first = failedRun(task, group(group));
        UUID second = failedRun(task("Other"), group(group));
        jdbc.update("UPDATE ai_ci_analyses SET due_at = ? WHERE pipeline_id = ?",
                Timestamp.from(clock.now.plusSeconds(46)), second);
        clock.pass(Duration.ofSeconds(46));
        duringCall(() -> {
            assertThat(poller.runOne()).isTrue();
            assertThat(state(second)).isEqualTo("WAITING");
        });
        drain();
        clock.pass(Duration.ofSeconds(11));
        drain();

        assertThat(state(first)).isEqualTo("READY");
        assertThat(state(second)).isEqualTo("READY");
        assertThat(modelCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("turned off or over the limit of the UTC day, a run is skipped; the next day counts anew")
    void offAndLimit() throws Exception {
        saveSettings(owner, false, 50).andExpect(status().isOk());
        UUID off = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(reason(off)).isEqualTo("OFF");

        saveSettings(owner, true, 1).andExpect(status().isOk());
        clock.now = Instant.parse("2026-12-30T23:58:00Z");
        UUID one = failedRun(task, group(null));
        UUID two = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(List.of(state(one), state(two))).containsExactlyInAnyOrder("READY", "SKIPPED");
        assertThat(jdbc.queryForList("SELECT reason FROM ai_ci_analyses WHERE reason IS NOT NULL", String.class))
                .contains("LIMIT");

        clock.now = Instant.parse("2026-12-31T00:01:00Z");
        UUID nextDay = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(nextDay)).isEqualTo("READY");
        assertThat(modelCalls()).isEqualTo(2);
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).contains("OFF", "LIMIT");
    }

    @Test
    @DisplayName("the operator flag off skips every automatic run, and a person can still ask")
    void operatorFlagOff() throws Exception {
        properties.getAutoAnalysis().setEnabled(false);
        try {
            UUID run = failedRun(task, group(null));
            clock.pass(Duration.ofSeconds(46));
            drain();
            assertThat(reason(run)).isEqualTo("OFF");
            request(task, member).andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("RUNNING"));
            drain();
            assertThat(state(run)).isEqualTo("READY");
        } finally {
            properties.getAutoAnalysis().setEnabled(true);
        }
    }

    @Test
    @DisplayName("GitCI unavailable is waited for up to 15 minutes, then FAILED without a call")
    void gitCiUnavailable() {
        UUID run = storedRun(context -> context);
        when(gitCi.findFailureContext(workspace, run)).thenThrow(new IllegalStateException("down"));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(run)).isEqualTo("WAITING");
        clock.pass(Duration.ofMinutes(16));
        jdbc.update("UPDATE ai_ci_analyses SET due_at = ?", Timestamp.from(clock.now));
        drain();
        assertThat(state(run)).isEqualTo("FAILED");
        assertThat(modelCalls()).isZero();
    }

    @Test
    @DisplayName("a provider failure leaves FAILED with the summary readable, and an event")
    void providerFails() throws Exception {
        doThrow(new AiProviderUnavailableException(5L, null)).when(gateway)
                .completeEntity(any(), anyString(), anyString(), any(), any(), any());
        UUID run = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(state(run)).isEqualTo("FAILED");
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).containsExactly("FAILED");
        read(task, member).andExpect(jsonPath("$.state").value("FAILED"))
                .andExpect(jsonPath("$.summaryMarkdown").value("- it broke"));
    }

    @Test
    @DisplayName("a lost lease ends in FAILED, is not called again and drops the late answer")
    void lostLease() {
        UUID run = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        duringCall(() -> {
            clock.pass(Duration.ofMinutes(6));
            assertThat(poller.runOne()).isTrue();
        });
        drain();
        assertThat(state(run)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT content FROM ai_ci_analyses WHERE pipeline_id = ?", String.class, run))
                .isNull();
        assertThat(modelCalls()).isEqualTo(1);
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).containsExactly("FAILED");
    }

    // ------------------------------------------------------------------ levels

    private static final CiFailureEvidence EVIDENCE = new CiFailureEvidence(1, List.of(new CiFailureEvidence.Failure(
            "E1", "javac", null, "cannot find symbol", "src/Order.java", 42, "build")), 1, List.of(), 0, false, null);

    private void withLevels(org.assertj.core.api.ThrowableAssert.ThrowingCallable work) throws Exception {
        properties.getAutoAnalysis().setLevelsEnabled(true);
        try {
            work.call();
        } catch (Exception | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new AssertionError(failure);
        } finally {
            properties.getAutoAnalysis().setLevelsEnabled(false);
        }
    }

    private int used() {
        return jdbc.queryForObject("SELECT COALESCE(SUM(used), 0) FROM ai_ci_analysis_days", Integer.class);
    }

    @Test
    @DisplayName("levels: evidence is enough without a summary, and the places come from it")
    void evidenceReplacesTheSummary() throws Exception {
        withLevels(() -> {
            UUID run = failedRun(task, group(null));
            when(gitCi.findFailureEvidence(workspace, run)).thenReturn(Optional.of(EVIDENCE));
            jdbc.update("UPDATE ai_ci_summaries SET source = 'FALLBACK', summary_markdown = ? WHERE pipeline_id = ?",
                    CiFailureSummarizerService.FALLBACK_SUMMARY, run.toString());
            clock.pass(Duration.ofSeconds(46));
            drain();

            read(task, member).andExpect(jsonPath("$.state").value("READY"))
                    .andExpect(jsonPath("$.analysis.level").value("HANDOFF"))
                    .andExpect(jsonPath("$.analysis.confidence").value("LOW"))
                    .andExpect(jsonPath("$.analysis.places[0].path").value("src/Order.java"))
                    .andExpect(jsonPath("$.analysis.places[0].line").value(42));
            assertThat(modelCalls()).isOne();
            assertThat(used()).isOne();
        });
    }

    @Test
    @DisplayName("levels: an automatic run without evidence costs nothing, is announced and is not shared")
    void noEvidenceNoCall() throws Exception {
        withLevels(() -> {
            UUID group = UUID.randomUUID();
            UUID first = failedRun(task, group(group));
            clock.pass(Duration.ofSeconds(46));
            drain();
            assertThat(state(first)).isEqualTo("READY");
            assertThat(modelCalls()).isZero();
            assertThat(used()).isZero();
            assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).containsExactly("READY");
            read(task, member).andExpect(jsonPath("$.analysis.level").value("HANDOFF"))
                    .andExpect(jsonPath("$.analysis.levelReason").value("NO_EVIDENCE"))
                    .andExpect(jsonPath("$.analysis.summary").isNotEmpty())
                    .andExpect(jsonPath("$.analysis.steps").isEmpty());

            UUID second = failedRun(task("Other"), group(group));
            when(gitCi.findFailureEvidence(workspace, second)).thenReturn(Optional.of(EVIDENCE));
            clock.pass(Duration.ofSeconds(46));
            drain();
            assertThat(modelCalls()).as("the later run has evidence of its own").isOne();
        });
    }

    @Test
    @DisplayName("levels: a request without evidence, or with evidence that cannot be read, uses the summary without a diff")
    void requestWithoutEvidence() throws Exception {
        withLevels(() -> {
            UUID run = failedRun(task, group(null));
            jdbc.update("UPDATE ai_ci_analyses SET state = 'SKIPPED'");
            request(task, member).andExpect(status().isAccepted());
            drain();
            read(task, member).andExpect(jsonPath("$.analysis.level").value("HANDOFF"))
                    .andExpect(jsonPath("$.analysis.steps[0]").isNotEmpty())
                    .andExpect(jsonPath("$.analysis.diff").value(org.hamcrest.Matchers.nullValue()));
            assertThat(modelCalls()).isOne();

            when(gitCi.findFailureEvidence(workspace, run)).thenThrow(new IllegalStateException("down"));
            request(task, member).andExpect(status().isAccepted());
            drain();
            read(task, member).andExpect(jsonPath("$.state").value("READY"))
                    .andExpect(jsonPath("$.lastAttemptFailed").value(false));
            assertThat(modelCalls()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("levels off: the evidence is not read and the analysis has no level")
    void levelsOff() throws Exception {
        UUID run = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        org.mockito.Mockito.verify(gitCi, org.mockito.Mockito.never()).findFailureEvidence(any(), any());
        read(task, member).andExpect(jsonPath("$.analysis.level").value(org.hamcrest.Matchers.nullValue()));
        assertThat(jdbc.queryForObject("SELECT content FROM ai_ci_analyses WHERE pipeline_id = ?", String.class, run))
                .doesNotContain("level", "places");
    }

    // ------------------------------------------------------------------ requests

    @Test
    @DisplayName("two requests at once make one call, send no event and do not use the daily count")
    void twoRequests() throws Exception {
        UUID run = failedRun(task, group(null));
        jdbc.update("DELETE FROM ai_ci_analyses");
        read(task, owner).andExpect(jsonPath("$.state").value("SKIPPED"));

        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var calls = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (User user : List.of(owner, member)) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return request(task, user).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (var call : calls) {
                assertThat(call.get(20, TimeUnit.SECONDS)).isEqualTo(202);
            }
        } finally {
            pool.shutdownNow();
        }
        drain();

        assertThat(state(run)).isEqualTo("READY");
        assertThat(modelCalls()).isEqualTo(1);
        assertThat(seen.events).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_ci_analysis_days", Integer.class)).isZero();
    }

    @Test
    @DisplayName("a request that fails keeps the earlier text and says so; one on a team fix keeps the fix")
    void failedRequestKeepsText() throws Exception {
        UUID run = failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        seen.events.clear();
        doThrow(new AiProviderUnavailableException(5L, null)).when(gateway)
                .completeEntity(any(), anyString(), anyString(), any(), any(), any());

        request(task, member).andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("RUNNING"))
                .andExpect(jsonPath("$.analysis.summary").isNotEmpty());
        drain();
        read(task, owner).andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.lastAttemptFailed").value(true))
                .andExpect(jsonPath("$.analysis.summary").isNotEmpty());

        jdbc.update("UPDATE ai_ci_analyses SET state = 'TEAM_FIX', content = NULL WHERE pipeline_id = ?", run);
        request(task, member).andExpect(status().isAccepted());
        drain();
        assertThat(state(run)).isEqualTo("TEAM_FIX");
        assertThat(seen.events).isEmpty();
    }

    @Test
    @DisplayName("a request before the rules have decided still ends the wait of the notification")
    void earlyRequestIsAnnounced() throws Exception {
        UUID run = failedRun(task, group(null));
        request(task, member).andExpect(status().isAccepted());
        drain();

        assertThat(state(run)).isEqualTo("READY");
        assertThat(seen.events).extracting(CiAnalysisFinishedEvent::result).containsExactly("READY");
        assertThat(modelCalls()).isOne();
    }

    @Test
    @DisplayName("an outsider reads and requests nothing; an empty personal limit is 429 with Retry-After")
    void outsiderAndPersonalLimit() throws Exception {
        failedRun(task, group(null));
        String refused = read(task, outsider).andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        assertThat(refused).doesNotContain("it broke");
        request(task, outsider).andExpect(status().isForbidden());

        for (int i = 0; i < 10; i++) {
            request(task, member).andExpect(status().isAccepted());
        }
        jdbc.update("UPDATE ai_ci_analyses SET state = 'READY', content = '{}', attempts = 100");
        request(task, member).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .exists(HttpHeaders.RETRY_AFTER));
        assertThat(jdbc.queryForObject("SELECT state FROM ai_ci_analyses", String.class)).isEqualTo("READY");
    }

    @Test
    @DisplayName("a task without a failed run reads NONE and starts nothing")
    void noFailedRun() throws Exception {
        read(task, member).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NONE"));
        read(UUID.randomUUID(), member).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TASK_NOT_FOUND"));
        assertThat(modelCalls()).isZero();
    }

    @Test
    @DisplayName("states are listed for runs of the workspace only, at most 50")
    void states() throws Exception {
        UUID run = failedRun(task, group(null));
        mockMvc.perform(auth(get(STATES, workspace).param("pipelineIds", run + "," + UUID.randomUUID()), member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].state").value("WAITING"))
                .andExpect(jsonPath("$.items[0].summaryMarkdown").value("- it broke"));
        mockMvc.perform(auth(get(STATES, workspace).param("pipelineIds", run.toString()), outsider))
                .andExpect(status().isForbidden());
        String many = String.join(",", java.util.stream.Stream.generate(() -> UUID.randomUUID().toString())
                .limit(51).toList());
        mockMvc.perform(auth(get(STATES, workspace).param("pipelineIds", many), member))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ settings, count, erasure

    @Test
    @DisplayName("members read the settings, owners and admins change them, values are checked")
    void settings() throws Exception {
        mockMvc.perform(auth(get(SETTINGS, workspace), member)).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.dailyLimit").value(50))
                .andExpect(jsonPath("$.language").value("vi"))
                .andExpect(jsonPath("$.usedToday").value(0))
                .andExpect(jsonPath("$.canEdit").value(false));
        saveSettings(member, false, 3).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
        saveSettings(outsider, false, 3).andExpect(status().isForbidden());
        for (int limit : new int[] {0, 501}) {
            saveSettings(owner, false, limit).andExpect(status().isBadRequest());
        }
        mockMvc.perform(auth(put(SETTINGS, workspace).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"language\":\"en\"}"), owner)).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_ci_analysis_settings WHERE workspace_id = ?",
                Integer.class, workspace)).isZero();

        jdbc.update("UPDATE workspace_members SET role = 'ADMIN' WHERE user_id = ?", member.id());
        saveSettings(member, false, 3).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.dailyLimit").value(3))
                .andExpect(jsonPath("$.canEdit").value(true));
    }

    @Test
    @DisplayName("parallel claims of the last unit of a day cannot pass the limit")
    void parallelCount() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var day = java.sql.Date.valueOf("2026-12-30");
        try {
            var calls = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return jdbcConsume(day, 3);
                }));
            }
            start.countDown();
            int granted = 0;
            for (var call : calls) {
                granted += call.get(20, TimeUnit.SECONDS);
            }
            assertThat(granted).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("erasing the workspace removes every row, and an answer that arrives later is not stored")
    void erasureDropsTheLateResult() {
        failedRun(task, group(null));
        saveSettingsQuietly();
        clock.pass(Duration.ofSeconds(46));
        duringCall(() -> transactions.executeWithoutResult(status -> eraser.eraseWorkspace(workspace)));
        drain();

        for (String table : List.of("ai_ci_analyses", "ai_ci_analysis_settings", "ai_ci_analysis_days")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE workspace_id = ?",
                    Integer.class, workspace)).as(table).isZero();
        }
        assertThat(seen.events).isEmpty();
    }

    @Test
    @DisplayName("a request that arrives between the claim and the start leaves the daily count alone")
    void requestBeforeTheStartTakesNoUnit() throws Exception {
        UUID run = failedRun(task, group(null));
        CiAnalysisSources interrupted = new CiAnalysisSources() {
            @Override
            public Optional<CiFailureContext> context(UUID workspaceId, UUID pipelineId) {
                try {
                    request(task, member).andExpect(status().isAccepted());
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                return sources.context(workspaceId, pipelineId);
            }

            @Override
            public Optional<TaskText> task(UUID workspaceId, UUID taskId) {
                return sources.task(workspaceId, taskId);
            }
        };
        clock.pass(Duration.ofSeconds(46));

        new CiAnalysisPoller(store, interrupted, new SuggestedFixGenerator(gateway, properties), events, fence,
                properties, new SimpleMeterRegistry(), clock).runOne();

        assertThat(state(run)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(used), 0) FROM ai_ci_analysis_days", Integer.class))
                .isZero();
        assertThat(modelCalls()).isZero();
    }

    @Test
    @DisplayName("after the team's fix failed an older analysis of the group is not reused, the new one is")
    void failedFixNeedsANewAnalysis() throws Exception {
        UUID group = UUID.randomUUID();
        failedRun(task, group(group));
        clock.pass(Duration.ofSeconds(46));
        drain();
        UUID fix = UUID.randomUUID();

        UUID again = failedRun(task, context -> context.group(group).teamFix(fix, true));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(modelCalls()).isEqualTo(2);
        read(task, member).andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.shared").value(false))
                .andExpect(jsonPath("$.reason").doesNotExist());

        UUID later = failedRun(task, context -> context.group(group).teamFix(fix, true));
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(modelCalls()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT source_pipeline_id FROM ai_ci_analyses WHERE pipeline_id = ?",
                UUID.class, later)).isEqualTo(again);
    }

    // ------------------------------------------------------------------ assistant

    @Test
    @DisplayName("earlier turns and a change asked for reach the prompt of every action, marked as untrusted")
    void historyReachesThePrompt() throws Exception {
        failedRun(task, group(null));
        jdbc.update("INSERT INTO task_comments(id, task_id, author_id, content) VALUES (?, ?, ?, 'please check')",
                UUID.randomUUID(), task, member.id());
        List<String> prompts = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            prompts.add(call.getArgument(1) + "\n" + call.getArgument(2));
            return call.callRealMethod();
        }).when(gateway).completeEntity(any(), anyString(), anyString(), any(), any(), any());
        doAnswer(call -> {
            prompts.add(call.getArgument(1) + "\n" + call.getArgument(2));
            return call.callRealMethod();
        }).when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), any(), any());
        doAnswer(call -> {
            prompts.add(call.getArgument(1) + "\n" + call.getArgument(2));
            return call.callRealMethod();
        }).when(gateway).completeText(any(), anyString(), anyString(), any(), any());

        for (String name : List.of("CREATE_CHECKLIST", "SUMMARIZE_TASK", "EXPLAIN_MORE", "DRAFT_FIX")) {
            prompts.clear();
            mockMvc.perform(auth(post(ACTIONS, task).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"action\":\"" + name + "\",\"history\":[{\"question\":\"merge the steps\","
                            + "\"answer\":\"- one\"}]}"), member)).andExpect(status().isOk());
            assertThat(prompts).as(name).singleElement().asString()
                    .contains("BEGIN CONVERSATION", "Asked: merge^the^steps", "END CONVERSATION");
        }

        prompts.clear();
        properties.getChat().setHistoryEnabled(false);
        try {
            mockMvc.perform(auth(post(ACTIONS, task).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"action\":\"CREATE_CHECKLIST\",\"history\":[{\"question\":\"old talk\",\"answer\":\"x\"}],"
                            + "\"revision\":{\"question\":\"split step two\",\"answer\":\"- one\"}}"), member))
                    .andExpect(status().isOk());
        } finally {
            properties.getChat().setHistoryEnabled(true);
        }
        assertThat(prompts).singleElement().asString().contains("Asked: split^step^two").doesNotContain("old^talk");

        prompts.clear();
        mockMvc.perform(auth(post("/api/v1/ai/tasks/{taskId}/checklist", task), member)).andExpect(status().isOk());
        assertThat(prompts).singleElement().asString().doesNotContain("CONVERSATION");
    }

    @Test
    @DisplayName("each action answers its kind of card and nothing is written")
    void actions() throws Exception {
        failedRun(task, group(null));
        jdbc.update("INSERT INTO task_comments(id, task_id, author_id, content) VALUES (?, ?, ?, 'please check')",
                UUID.randomUUID(), task, member.id());
        int before = written();
        action(member, "CREATE_CHECKLIST").andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("CHECKLIST")).andExpect(jsonPath("$.items[0]").isNotEmpty());
        for (String name : List.of("EXPLAIN_MORE", "SUMMARIZE_CHANGES", "SUMMARIZE_TASK", "WHAT_BLOCKS")) {
            action(member, name).andExpect(status().isOk()).andExpect(jsonPath("$.action").value(name))
                    .andExpect(jsonPath("$.kind").value("TEXT")).andExpect(jsonPath("$.text").isNotEmpty());
        }
        action(member, "DRAFT_FIX").andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("FIX"))
                .andExpect(jsonPath("$.fix.sign").isNotEmpty()).andExpect(jsonPath("$.fix.summary").isNotEmpty());
        action(member, "DRAFT_COMMENT").andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("COMMENT"))
                .andExpect(jsonPath("$.text").isNotEmpty());
        assertThat(written()).isEqualTo(before);
    }

    @Test
    @DisplayName("an unknown action, an outsider and a task without failure are refused before any call")
    void refusedActions() throws Exception {
        action(member, "DELETE_TASK").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AI_ACTION_INVALID"));
        action(outsider, "WHAT_BLOCKS").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        action(member, "DRAFT_FIX").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CI_SUMMARY_NOT_FOUND"));
        assertThat(modelCalls()).isZero();
    }

    @Test
    @DisplayName("a fallback summary is no evidence: no model call, no filler text, and a retry works once it is replaced")
    void fallbackSummaryIsNoEvidence() throws Exception {
        UUID run = failedRun(task, group(null));
        jdbc.update("UPDATE ai_ci_summaries SET source = 'FALLBACK', summary_markdown = ? WHERE pipeline_id = ?",
                CiFailureSummarizerService.FALLBACK_SUMMARY, run.toString());
        clock.pass(Duration.ofSeconds(46));
        drain();
        assertThat(modelCalls()).isZero();
        read(task, member).andExpect(jsonPath("$.state").value("FAILED"))
                .andExpect(jsonPath("$.summaryMarkdown").value(org.hamcrest.Matchers.nullValue()));

        CiAnalysisSources reading = new CiAnalysisSources() {
            @Override public java.util.Optional<io.devflow.gitci.api.CiFailureContext> context(UUID w, UUID p) {
                return sources.context(w, p);
            }
            @Override public java.util.Optional<TaskText> task(UUID w, UUID id) {
                return sources.task(w, id);
            }
            @Override public void summarizeAgain(UUID w, UUID p) {
                jdbc.update("UPDATE ai_ci_summaries SET source = 'LLM', summary_markdown = '- it broke' "
                        + "WHERE pipeline_id = ?", p.toString());
            }
        };
        request(task, member).andExpect(status().isAccepted());
        new CiAnalysisPoller(store, reading, new SuggestedFixGenerator(gateway, properties), events, fence, properties,
                new SimpleMeterRegistry(), clock).runOne();
        read(task, member).andExpect(jsonPath("$.state").value("READY"))
                .andExpect(jsonPath("$.summaryMarkdown").value("- it broke"));
        assertThat(modelCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("a conversation about a task carries its stored analysis as marked data")
    void chatWithContext() {
        failedRun(task, group(null));
        clock.pass(Duration.ofSeconds(46));
        drain();
        List<String> prompts = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            prompts.add(call.getArgument(2));
            return call.callRealMethod();
        }).when(gateway).completeText(any(), anyString(), anyString(), any(), any());

        List<ChatMessageResponse> frames = ask(member, task, "what should I check first?");

        assertThat(frames).extracting(ChatMessageResponse::type).contains(ChatMessageType.END)
                .doesNotContain(ChatMessageType.ERROR);
        assertThat(prompts).singleElement().asString()
                .contains("BEGIN TASK CONTEXT", "Checkout^button^fails", "Stored analysis", "it^broke",
                        "what should I check first?");
    }

    @Test
    @DisplayName("a task of another workspace in the chat is refused without a call")
    void chatWithForeignTask() {
        List<ChatMessageResponse> frames = ask(member, UUID.randomUUID(), "what is in it?");

        assertThat(frames).singleElement().satisfies(frame -> {
            assertThat(frame.type()).isEqualTo(ChatMessageType.ERROR);
            assertThat(frame.toString()).contains("WORKSPACE_ACCESS_DENIED");
        });
        assertThat(modelCalls()).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private List<ChatMessageResponse> ask(User user, UUID contextTask, String message) {
        List<ChatMessageResponse> frames = new CopyOnWriteArrayList<>();
        var answer = chat.handleChat(user.id(), new ChatMessageRequest(UUID.randomUUID(), workspace, null, message,
                null, null, contextTask), frame -> frames.add(frame));
        try {
            assertThat(answer.awaitEnd(Duration.ofSeconds(20))).isTrue();
        } catch (InterruptedException stop) {
            throw new IllegalStateException(stop);
        }
        return frames;
    }

    private int jdbcConsume(java.sql.Date day, int limit) {
        return jdbc.update("""
                INSERT INTO ai_ci_analysis_days (workspace_id, day, used) VALUES (?, ?, 1)
                ON CONFLICT (workspace_id, day) DO UPDATE SET used = ai_ci_analysis_days.used + 1
                WHERE ai_ci_analysis_days.used < ?
                """, workspace, day, limit);
    }

    private int written() {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM task_checklist_items) "
                + "+ (SELECT COUNT(*) FROM task_comments) + (SELECT COUNT(*) FROM ai_ci_analyses)", Integer.class);
    }

    private void drain() {
        for (int i = 0; i < 20 && poller.runOne(); i++) {
            // until nothing is due
        }
    }

    /** Runs {@code work} once, while the first model call is in flight. */
    private void duringCall(Runnable work) {
        boolean[] done = {false};
        doAnswer(call -> {
            if (!done[0]) {
                done[0] = true;
                work.run();
            }
            return call.callRealMethod();
        }).when(gateway).completeEntity(any(), anyString(), anyString(), any(), any(), any());
    }

    private long modelCalls() {
        return mockingDetails(gateway).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("completeEntity")
                        && call.getMethod().getParameterCount() == 6)
                .count();
    }

    private static final class Context {
        private UUID group;
        private boolean grouping = true;
        private List<UUID> tasks;
        private boolean superseded;
        private UUID fix;
        private boolean fixFailed;
        private boolean repeated;

        Context group(UUID value) {
            group = value;
            return this;
        }

        Context grouping(boolean finished) {
            grouping = finished;
            return this;
        }

        Context tasks(List<UUID> value) {
            tasks = value;
            return this;
        }

        Context superseded(boolean value) {
            superseded = value;
            return this;
        }

        Context teamFix(UUID failure, boolean failed) {
            fix = failure;
            fixFailed = failed;
            return this;
        }

        Context repeated(boolean value) {
            repeated = value;
            return this;
        }
    }

    private static java.util.function.UnaryOperator<Context> group(UUID group) {
        return context -> context.group(group);
    }

    private UUID storedRun(java.util.function.UnaryOperator<Context> change) {
        return failedRun(task, change);
    }

    /** A failed run of the task with its summary stored the way the monolith stores it, and what GitCI says of it. */
    private UUID failedRun(UUID taskId, java.util.function.UnaryOperator<Context> change) {
        UUID run = UUID.randomUUID();
        UUID failure = UUID.randomUUID();
        Context context = new Context();
        context.tasks = List.of(taskId);
        change.apply(context);
        transactions.executeWithoutResult(status -> summaryWriter.save(new CiSummaryEntity(run.toString(), workspace,
                "77", 1, "org/api", SHA, "- it broke", CiSummarySource.LLM)));
        // The writer uses the real time, the poller of this test its own.
        jdbc.update("UPDATE ai_ci_analyses SET due_at = ?, created_at = ? WHERE pipeline_id = ?",
                Timestamp.from(clock.now.plusSeconds(45)), Timestamp.from(clock.now), run);
        when(gitCi.findFailureContext(workspace, run)).thenReturn(Optional.of(new CiFailureContext(run, failure,
                UUID.randomUUID(), context.group, context.grouping, "build", context.tasks, context.superseded,
                context.fix, context.fixFailed, context.repeated)));
        when(gitCi.findLatestFailedAttemptForTask(workspace, taskId)).thenReturn(Optional.of(
                new TaskFailedCiAttempt(run, "77", 1, failure, "READY", null, SHA, "org/api", clock.now)));
        return run;
    }

    private String state(UUID run) {
        return jdbc.queryForObject("SELECT state FROM ai_ci_analyses WHERE pipeline_id = ?", String.class, run);
    }

    private String reason(UUID run) {
        return jdbc.queryForObject("SELECT reason FROM ai_ci_analyses WHERE pipeline_id = ?", String.class, run);
    }

    private ResultActions read(UUID taskId, User user) throws Exception {
        return mockMvc.perform(auth(get(ANALYSIS, taskId), user));
    }

    private ResultActions request(UUID taskId, User user) throws Exception {
        return mockMvc.perform(auth(post(ANALYSIS, taskId), user));
    }

    private ResultActions action(User user, String action) throws Exception {
        return mockMvc.perform(auth(post(ACTIONS, task).contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"" + action + "\",\"language\":\"en\"}"), user));
    }

    private ResultActions saveSettings(User user, boolean enabled, int limit) throws Exception {
        return mockMvc.perform(auth(put(SETTINGS, workspace).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + enabled + ",\"dailyLimit\":" + limit + ",\"language\":\"en\"}"), user));
    }

    private void saveSettingsQuietly() {
        try {
            saveSettings(owner, true, 5).andExpect(status().isOk());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder auth(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, User user) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + tokens.generateAccessToken(user.id(), user.email()));
    }

    private UUID task(String title) {
        UUID id = UUID.randomUUID();
        Integer position = jdbc.queryForObject("SELECT COUNT(*) FROM tasks WHERE column_id = ?", Integer.class,
                column);
        jdbc.update("INSERT INTO tasks(id, column_id, title, position) VALUES (?, ?, ?, ?)", id, column, title,
                position);
        return id;
    }

    private void join(User user, String role) {
        jdbc.update("INSERT INTO workspace_members(id, workspace_id, user_id, role) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), workspace, user.id(), role);
    }

    private User user(String label) {
        UUID id = UUID.randomUUID();
        String email = label + "-" + id + "@devflow.test";
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at) "
                + "VALUES (?, ?, 'test-hash', ?, 'ACTIVE', now())", id, email, label);
        return new User(id, email);
    }
}
