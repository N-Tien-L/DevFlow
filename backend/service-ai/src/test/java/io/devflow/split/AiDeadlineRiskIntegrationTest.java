package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.ai.internal.risk.DeadlineRiskScanJob;
import io.devflow.ai.internal.risk.DeadlineRiskScanJob.Outcome;
import io.devflow.ai.internal.risk.RiskDataPurgeJob;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.CronTask;
import org.testcontainers.containers.PostgreSQLContainer;

/** The monolith's deadline-risk scan and purge in the split AI service, against signed reads of Board and Auth. */
@ExtendWith(OutputCaptureExtension.class)
class AiDeadlineRiskIntegrationTest {
    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID ASSIGNEE = UUID.randomUUID();
    private static final AtomicInteger PROVIDER_CALLS = new AtomicInteger();
    private static final AtomicInteger OPEN_TRANSACTIONS = new AtomicInteger();
    private static final List<String> BOARD_READS = java.util.Collections.synchronizedList(new ArrayList<>());
    private static final List<String> AUTH_READS = java.util.Collections.synchronizedList(new ArrayList<>());
    private static volatile Supplier<String> board = () -> "[]";
    private static volatile Supplier<String> auth = () -> "true";
    private static final List<String> GIT_READS = java.util.Collections.synchronizedList(new ArrayList<>());
    private static volatile Supplier<String> failingCi = () -> "";

    @TempDir static Path temp;
    private static DataSource data;
    private static JdbcTemplate jdbc;
    private static HttpServer boards;
    private static HttpServer auths;
    private static HttpServer gits;
    private static HttpServer provider;

    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    @BeforeAll
    static void start() throws Exception {
        PG.start();
        data = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        Flyway.configure().dataSource(data).defaultSchema("public").schemas("history")
                .locations("filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath()).load().migrate();
        Files.write(temp.resolve("split.key"), KEY);
        Files.writeString(temp.resolve("provider.key"), "provider-key\n");
        boards = server();
        auths = server();
        gits = server();
        ScopedReads.registerHandler(boards, "board", KEY, parts -> {
            noteTransactions();
            BOARD_READS.add(String.join("/", Arrays.asList(parts).subList(4, parts.length)));
            return board.get();
        });
        ScopedReads.registerHandler(auths, "auth", KEY, parts -> {
            noteTransactions();
            AUTH_READS.add(parts[4] + "/" + parts[5]);
            return "workspace".equals(parts[4]) && WORKSPACE.toString().equals(parts[5]) ? auth.get() : "false";
        });
        ScopedReads.registerHandler(gits, "gitci", KEY, parts -> {
            noteTransactions();
            GIT_READS.add(String.join("/", Arrays.asList(parts).subList(4, parts.length)));
            String failed = failingCi.get();
            var answer = JSON.createObjectNode().put("workspaceId", parts[5]);
            var items = answer.putArray("items");
            if (!failed.isEmpty()) {
                items.addObject().put("taskId", failed).putObject("ci").put("status", "FAILED");
            }
            return answer.toString();
        });
        provider = server();
        provider.createContext("/", exchange -> {
            PROVIDER_CALLS.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        boards.start();
        auths.start();
        gits.start();
        provider.start();
    }

    @AfterAll
    static void stop() {
        boards.stop(0);
        auths.stop(0);
        gits.stop(0);
        provider.stop(0);
        PG.stop();
    }

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE ai_deadline_risk_flags, ai_task_completions, ai_ci_summaries, split_transport_outbox,"
                + " split_transport_sequences CASCADE");
        BOARD_READS.clear();
        AUTH_READS.clear();
        GIT_READS.clear();
        failingCi = () -> "";
        PROVIDER_CALLS.set(0);
        OPEN_TRANSACTIONS.set(0);
        board = () -> "[]";
        auth = () -> "true";
    }

    @AfterEach
    void close() {
        contexts.reversed().forEach(ConfigurableApplicationContext::close);
        contexts.clear();
    }

    @Test
    void aTaskAtRiskIsFlaggedAndAnnouncedOnceAlsoAfterARestart(CapturedOutput output) throws Exception {
        var task = due(Duration.ofHours(20).plusMinutes(30), "TODO");
        due(List.of(task, due(Duration.ofDays(5), "IN_PROGRESS")));
        var ai = ai();

        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);

        assertThat(jdbc.queryForMap("SELECT * FROM ai_deadline_risk_flags")).containsEntry("task_id", task.id())
                .containsEntry("workspace_id", WORKSPACE).containsEntry("assignee_id", ASSIGNEE)
                .containsEntry("severity", "HIGH");
        var event = jdbc.queryForMap("SELECT * FROM split_transport_outbox");
        assertThat(event).containsEntry("event_type", "risk.deadline_flagged").containsEntry("producer", "ai")
                .containsEntry("workspace_id", WORKSPACE).containsEntry("aggregate_id", task.id());
        JsonNode payload = JSON.readTree(event.get("payload_json").toString());
        assertThat(payload).isEqualTo(JSON.createObjectNode().put("taskId", task.id().toString())
                .put("assigneeId", ASSIGNEE.toString()).put("dueDate", task.dueDate().toString())
                .put("severity", "HIGH").put("reason", "Due in 20 hours and not started")
                .set("reasons", JSON.readTree("[{\"code\":\"NOT_STARTED\",\"hours\":20}]")));
        assertThat(jdbc.queryForList("SELECT destination FROM split_transport_deliveries", String.class))
                .containsExactly("notification");

        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        ai.close();
        assertThat(scan(ai())).isEqualTo(Outcome.SUCCESS);
        assertThat(events()).isEqualTo(1);

        assertThat(OPEN_TRANSACTIONS).as("transactions open while another service answers").hasValue(0);
        assertThat(PROVIDER_CALLS).as("the rules need no AI provider").hasValue(0);
        assertThat(BOARD_READS).hasSize(3).allMatch(read -> read.matches("due-tasks/[0-9]{13}/[0-9]{13}/501"));
        String[] window = BOARD_READS.getFirst().split("/");
        assertThat(Duration.ofMillis(Long.parseLong(window[2]) - Long.parseLong(window[1]))).isEqualTo(Duration.ofDays(10));
        assertThat(output.getAll()).contains("Deadline risk flagged task=" + task.id()).doesNotContain("provider-key");
    }

    @Test
    void priorityPointsBlocksAndCiExplainTheAlert() throws Exception {
        var task = due(Duration.ofHours(20).plusMinutes(30), "IN_PROGRESS");
        var later = due(Duration.ofHours(21), "IN_PROGRESS");
        String page = json(List.of(task, later)).replaceFirst("\"statusCategory\"",
                "\"priority\":\"URGENT\",\"storyPoints\":8,\"blocked\":true,\"statusCategory\"");
        board = () -> page;
        failingCi = () -> task.id().toString();

        assertThat(scan(ai())).isEqualTo(Outcome.SUCCESS);

        var payload = JSON.readTree(jdbc.queryForObject(
                "SELECT payload_json FROM split_transport_outbox WHERE aggregate_id = ?", String.class, task.id()));
        assertThat(payload.path("severity").asText()).isEqualTo("HIGH");
        assertThat(payload.path("reasons").findValuesAsText("code"))
                .containsExactly("NOT_FINISHED", "LARGE", "URGENT", "BLOCKED", "CI_FAILED");
        assertThat(payload.path("reasons").findValuesAsText("hours")).containsOnly("20");
        // Board of an older release sends none of the new fields, and the task is judged by the others.
        assertThat(jdbc.queryForObject("SELECT payload_json->>'severity' FROM split_transport_outbox WHERE aggregate_id=?",
                String.class, later.id())).isEqualTo("MEDIUM");
        assertThat(GIT_READS).containsExactly("task-git/" + WORKSPACE + "/" + task.id() + "," + later.id());
        assertThat(OPEN_TRANSACTIONS).hasValue(0);
    }

    @Test
    void withoutCiTheScanGoesOnAndTheNextRunRaisesTheLevel() {
        var ai = ai();
        var task = due(Duration.ofHours(20), "IN_PROGRESS");
        failingCi = () -> {
            throw new IllegalStateException("GitCI is down");
        };
        assertThat(scan(ai, task)).isEqualTo(Outcome.PARTIAL);
        assertThat(severities()).containsExactly("MEDIUM");

        failingCi = () -> task.id().toString();
        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        assertThat(severities()).containsExactly("MEDIUM", "HIGH");
    }

    @Test
    void anotherSeverityDueDateOrAssigneeIsAnotherAlert() {
        var ai = ai();
        var task = due(Duration.ofHours(60), "TODO");
        scan(ai, task);
        assertThat(severities()).containsExactly("MEDIUM");

        scan(ai);
        assertThat(events()).isEqualTo(1);

        var moved = new Due(task.id(), WORKSPACE, ASSIGNEE, now.plus(Duration.ofHours(10)), "TODO");
        scan(ai, moved);
        assertThat(severities()).containsExactly("MEDIUM", "HIGH");
        // Started since: a lower severity for the same date says nothing new.
        scan(ai, new Due(task.id(), WORKSPACE, ASSIGNEE, moved.dueDate(), "IN_PROGRESS"));
        assertThat(events()).isEqualTo(2);

        UUID next = UUID.randomUUID();
        var reassigned = new Due(task.id(), WORKSPACE, next, moved.dueDate(), "IN_PROGRESS");
        scan(ai, reassigned);
        scan(ai, reassigned);
        assertThat(severities()).containsExactly("MEDIUM", "HIGH", "MEDIUM");
        // The same date and assignee, now worse.
        scan(ai, new Due(task.id(), WORKSPACE, next, moved.dueDate(), "TODO"));
        assertThat(severities()).containsExactly("MEDIUM", "HIGH", "MEDIUM", "HIGH");
        assertThat(jdbc.queryForList("SELECT sequence_number FROM split_transport_deliveries ORDER BY 1", Long.class))
                .containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void twoContainersAnnounceEveryTaskOnce() throws Exception {
        var tasks = new ArrayList<Due>();
        for (int i = 0; i < 40; i++) tasks.add(due(Duration.ofHours(1).plusMinutes(i), "TODO"));
        due(tasks);
        var first = ai();
        var second = ai();
        var go = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var runs = List.of(first, second).stream().map(ai -> CompletableFuture.supplyAsync(() -> {
                try {
                    go.await();
                } catch (InterruptedException stop) {
                    throw new IllegalStateException(stop);
                }
                return scan(ai);
            }, threads)).toList();
            go.countDown();
            for (var run : runs) assertThat(run.get()).isEqualTo(Outcome.SUCCESS);
        }
        assertThat(events()).isEqualTo(40);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT aggregate_id) FROM split_transport_outbox", Integer.class))
                .isEqualTo(40);
    }

    @Test
    void theFlagAndItsEventAreStoredTogetherOrNotAtAll() {
        var ai = ai();
        jdbc.execute("ALTER TABLE split_transport_deliveries ADD CONSTRAINT refuse CHECK (destination <> 'notification')");
        try {
            assertThat(scan(ai, due(Duration.ofHours(3), "TODO"))).isEqualTo(Outcome.PARTIAL);
            assertThat(flags()).isZero();
            assertThat(events()).isZero();
        } finally {
            jdbc.execute("ALTER TABLE split_transport_deliveries DROP CONSTRAINT refuse");
        }
        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        assertThat(flags()).isEqualTo(1);
        assertThat(events()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"down", "late", "empty", "null", "object", "cut", "too many", "unknown state", "finished",
            "outside the window", "without assignee", "without workspace", "twice", "wrong order", "another field"})
    void aBoardWithoutAUsableAnswerSkipsTheRunAndTheNextOneCatchesUp(String fault) {
        var ai = ai("--devflow.ai.risk.max-tasks-per-run=2");
        var good = due(Duration.ofHours(3), "TODO");
        String valid = json(List.of(good));
        board = switch (fault) {
            case "down" -> () -> {
                throw new IllegalStateException("Board is down");
            };
            case "late" -> () -> {
                pause(6_000);
                return valid;
            };
            case "empty" -> () -> "";
            case "null" -> () -> "null";
            case "object" -> () -> "{}";
            case "cut" -> () -> valid.substring(0, valid.length() - 4);
            case "too many" -> () -> json(List.of(good, due(Duration.ofHours(4), "TODO"),
                    due(Duration.ofHours(5), "TODO"), due(Duration.ofHours(6), "TODO")));
            case "unknown state" -> () -> valid.replace("TODO", "SOMEDAY");
            case "finished" -> () -> valid.replace("TODO", "DONE");
            case "outside the window" -> () -> json(List.of(good, due(Duration.ofDays(9), "TODO")));
            case "without assignee" -> () -> valid.replace("\"" + ASSIGNEE + "\"", "null");
            case "without workspace" -> () -> valid.replace("workspaceId", "space");
            case "twice" -> () -> json(List.of(good, good));
            case "wrong order" -> () -> json(List.of(due(Duration.ofHours(4), "TODO"), good));
            default -> () -> valid.replace("\"taskId\"", "\"title\":\"private\",\"taskId\"");
        };

        assertThat(scan(ai)).isEqualTo(Outcome.FAILURE);
        assertThat(flags() + events()).isZero();

        board = () -> valid;
        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        assertThat(events()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"down", "late", "", "yes", "TRUE", "false"})
    void withoutAClearYesFromAuthNothingIsFlagged(String answer) {
        var ai = ai();
        auth = switch (answer) {
            case "down" -> () -> {
                throw new IllegalStateException("Auth is down");
            };
            case "late" -> () -> {
                pause(3_000);
                return "true";
            };
            default -> () -> answer;
        };
        assertThat(scan(ai, due(Duration.ofHours(3), "TODO"))).isEqualTo(Outcome.PARTIAL);
        assertThat(flags() + events()).isZero();

        auth = () -> "true";
        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        assertThat(events()).isEqualTo(1);
    }

    @Test
    void authIsAskedOncePerWorkspaceInEachRunThatHasSomethingNew() {
        var ai = ai();
        UUID gone = UUID.randomUUID();
        var tasks = new ArrayList<Due>();
        for (int i = 0; i < 6; i++) {
            tasks.add(new Due(UUID.randomUUID(), i % 2 == 0 ? WORKSPACE : gone, ASSIGNEE,
                    now.plus(Duration.ofHours(1 + i)), "TODO"));
        }
        due(tasks);
        assertThat(scan(ai)).isEqualTo(Outcome.PARTIAL);
        assertThat(AUTH_READS).containsExactly("workspace/" + WORKSPACE, "workspace/" + gone);
        assertThat(jdbc.queryForList("SELECT DISTINCT workspace_id FROM split_transport_outbox", UUID.class))
                .containsExactly(WORKSPACE);

        // The next run does not trust the answer of the one before, and asks only about what is new.
        AUTH_READS.clear();
        auth = () -> {
            throw new IllegalStateException("Auth is down");
        };
        tasks.add(due(Duration.ofHours(8), "TODO"));
        tasks.add(due(Duration.ofHours(9), "TODO"));
        tasks.removeIf(task -> task.workspace().equals(gone));
        due(tasks);
        assertThat(scan(ai)).isEqualTo(Outcome.PARTIAL);
        assertThat(AUTH_READS).containsExactly("workspace/" + WORKSPACE);
        assertThat(events()).isEqualTo(3);
        auth = () -> "true";
        assertThat(scan(ai)).isEqualTo(Outcome.SUCCESS);
        assertThat(events()).isEqualTo(5);
    }

    @Test
    void theSlowPaceRuleCountsTheCompletionsOfTheWorkspace() {
        var ai = ai();
        for (int i = 0; i < 2; i++) completion(WORKSPACE, Duration.ofDays(1 + i));
        completion(WORKSPACE, Duration.ofDays(15));
        completion(UUID.randomUUID(), Duration.ofDays(1));
        // Two completions in 14 days let one task in the next seven days pass, but not two.
        scan(ai, due(Duration.ofDays(5), "TODO"));
        assertThat(events()).isZero();

        due(List.of(due(Duration.ofDays(5), "TODO"), due(Duration.ofDays(6), "TODO")));
        scan(ai);
        assertThat(severities()).containsExactly("LOW", "LOW");
        assertThat(jdbc.queryForList("SELECT payload_json->>'reason' FROM split_transport_outbox", String.class))
                .allMatch(reason -> reason.endsWith("and the workspace's recent pace is behind"));
    }

    @Test
    void thePurgeRemovesInBatchesWhatTheMonolithRemovesAndNothingElse() {
        for (int days : List.of(29, 31)) completion(WORKSPACE, Duration.ofDays(days));
        jdbc.update("""
                INSERT INTO ai_task_completions (task_id, workspace_id, completed_at)
                SELECT gen_random_uuid(), ?, now() - interval '40 days' FROM generate_series(1, 2500)
                """, WORKSPACE);
        for (int hours : List.of(-24, 95, 97)) {
            jdbc.update("""
                    INSERT INTO ai_deadline_risk_flags
                        (task_id, due_date, assignee_id, workspace_id, severity, severity_rank, flagged_at)
                    VALUES (gen_random_uuid(), now() - make_interval(hours => ?), ?, ?, 'LOW', 1, now())
                    """, hours, ASSIGNEE, WORKSPACE);
        }
        jdbc.update("""
                INSERT INTO ai_ci_summaries (pipeline_id, workspace_id, provider_run_id, run_attempt, repo, commit_sha,
                    summary_markdown, source, created_at, updated_at)
                VALUES ('p', ?, '1', 1, 'a/b', ?, 's', 'LLM', now() - interval '1 year', now() - interval '1 year')
                """, WORKSPACE, "a".repeat(40));

        jdbc.update("DELETE FROM ai_answer_outcomes");
        jdbc.update("""
                INSERT INTO ai_answer_outcomes (id, workspace_id, feature, model, shown_at)
                SELECT gen_random_uuid(), ?, 'suggested_fix', 'm', now() - make_interval(days => 89 + n % 2 * 2)
                FROM generate_series(1, 2200) n
                """, WORKSPACE);

        // 1100 of the records are older than 90 days. They go although the record is off.
        assertThat(ai().getBean(RiskDataPurgeJob.class).purge()).isEqualTo(3602);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_answer_outcomes", Integer.class)).isEqualTo(1100);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_task_completions", Integer.class)).isEqualTo(1);
        assertThat(flags()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_ci_summaries", Integer.class)).isEqualTo(1);
    }

    @Test
    void onlyTheScanAndThePurgeAreScheduledAtTheTimesOfTheMonolith() {
        var ai = ai();
        var jobs = ai.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();

        assertThat(jobs).extracting(Object::toString).containsExactlyInAnyOrder(
                "io.devflow.ai.internal.risk.DeadlineRiskScanJob.scheduledScan",
                "io.devflow.ai.internal.risk.RiskDataPurgeJob.scheduledPurge");
        assertThat(jobs).extracting(job -> ((CronTask) job.getTask()).getExpression())
                .containsExactlyInAnyOrder("0 15 * * * *", "0 40 3 * * *");
        assertThat(ai.getBean(ThreadPoolTaskScheduler.class).getScheduledThreadPoolExecutor().getCorePoolSize())
                .isEqualTo(1);
    }

    @Test
    void theSettingOfTheMonolithRunsTheScanAtAnotherTimeOrNever() {
        due(List.of(due(Duration.ofHours(3), "TODO")));
        ai("--AI_RISK_SCAN_CRON=* * * * * *", "--AI_RISK_SCAN_ENABLED=false");
        pause(2_500);
        assertThat(BOARD_READS).isEmpty();

        ai("--AI_RISK_SCAN_CRON=* * * * * *");
        for (int i = 0; i < 50 && BOARD_READS.size() < 3; i++) pause(200);
        assertThat(BOARD_READS).hasSizeGreaterThanOrEqualTo(3);
        assertThat(events()).isEqualTo(1);
    }

    private record Due(UUID id, UUID workspace, UUID assignee, Instant dueDate, String state) {}

    private Due due(Duration left, String state) {
        return new Due(UUID.randomUUID(), WORKSPACE, ASSIGNEE, now.plus(left), state);
    }

    private static void due(List<Due> tasks) {
        String page = json(tasks);
        board = () -> page;
    }

    private static String json(List<Due> tasks) {
        var rows = JSON.createArrayNode();
        tasks.forEach(task -> rows.addObject().put("taskId", task.id().toString())
                .put("workspaceId", task.workspace().toString()).put("assigneeId", task.assignee().toString())
                .put("dueDate", task.dueDate().toString()).put("statusCategory", task.state()));
        return rows.toString();
    }

    private static Outcome scan(ConfigurableApplicationContext ai, Due... tasks) {
        if (tasks.length > 0) due(List.of(tasks));
        return ai.getBean(DeadlineRiskScanJob.class).scan();
    }

    private static int events() {
        return jdbc.queryForObject("SELECT count(*) FROM split_transport_outbox", Integer.class);
    }

    private static int flags() {
        return jdbc.queryForObject("SELECT count(*) FROM ai_deadline_risk_flags", Integer.class);
    }

    private static List<String> severities() {
        return jdbc.queryForList("SELECT payload_json->>'severity' FROM split_transport_outbox ORDER BY occurred_at",
                String.class);
    }

    private static void completion(UUID workspace, Duration ago) {
        jdbc.update("INSERT INTO ai_task_completions (task_id, workspace_id, completed_at)"
                + " VALUES (gen_random_uuid(), ?, now() - make_interval(secs => ?))", workspace, ago.toSeconds());
    }

    private static void noteTransactions() {
        OPEN_TRANSACTIONS.addAndGet(jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE state LIKE 'idle in transaction%' AND datname = current_database()""", Integer.class));
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }

    private static HttpServer server() throws java.io.IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private ConfigurableApplicationContext ai(String... options) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", "ai", "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            beans.registerSingleton("aiDataSource", data);
            AiApplication.registerRest(beans);
            AiApplication.registerRiskJobs(beans);
        });
        var args = new ArrayList<>(List.of("--devflow.split.internal-secret-file=" + temp.resolve("split.key"),
                "--devflow.split.ai-provider-key-file=" + temp.resolve("provider.key"),
                "--devflow.ai.gemini.base-url=" + url(provider),
                "--devflow.split.board-reads-url=" + url(boards), "--devflow.split.auth-reads-url=" + url(auths),
                "--devflow.split.gitci-reads-url=" + url(gits)));
        args.addAll(Arrays.asList(options));
        var context = app.run(args.toArray(String[]::new));
        contexts.add(context);
        return context;
    }
}
