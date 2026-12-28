package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.board.internal.BoardDraftSaveService;
import io.devflow.board.internal.BoardRecurringTaskScheduler;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.testcontainers.containers.PostgreSQLContainer;

/** Recurring tasks, draft saving and their two scheduled jobs in the split Board (W2B.3). */
class BoardRecurringSplitIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID OWNER_USER = UUID.randomUUID();
    private static final UUID FOREIGN_USER = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final Map<UUID, String> ROLES = new ConcurrentHashMap<>();
    /** Users Auth no longer counts as members of WORKSPACE. */
    private static final Set<UUID> GONE = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean SESSION_REVOKED = new AtomicBoolean(false);
    private static final AtomicBoolean MEMBER_READS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicReference<String> UNANSWERED = new AtomicReference<>();
    private static final List<String> MEMBER_READS = new CopyOnWriteArrayList<>();
    private static final List<io.devflow.board.api.BoardMutationMessage> HINTS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer auth;
    private static HttpServer reads;
    private static String[] boardArguments;
    private static String[] gatewayArguments;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

    @BeforeAll
    static void startStack() throws IOException {
        POSTGRES.start();
        var migration = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(migration);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(migration, "classpath:db/migration").migrate();
        jdbc.execute("CREATE ROLE board_runtime LOGIN PASSWORD 'local-test-only'");
        jdbc.execute("GRANT USAGE ON SCHEMA public TO board_runtime");
        jdbc.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO board_runtime");
        runtime = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "board_runtime", "local-test-only");

        Path keyFile = Files.write(temp.resolve("split.key"), KEY);
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        auth.createContext("/", BoardRecurringSplitIntegrationTest::authDecision);
        auth.start();
        // The real private-read server, so its caller allowlist is part of the test.
        reads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(reads, "auth", KEY, parts -> {
            if (!MEMBER_READS_AVAILABLE.get() || parts[6].equals(UNANSWERED.get())) throw new IllegalStateException("Auth database unavailable");
            MEMBER_READS.add(String.join("/", parts[4], parts[5], parts[6]));
            UUID user = UUID.fromString(parts[6]);
            return Boolean.toString(WORKSPACE.toString().equals(parts[5]) && !GONE.contains(user));
        });
        reads.start();
        String authUrl = "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort();
        String key = "--devflow.split.internal-secret-file=" + keyFile;
        boardArguments = new String[] {authUrl, key,
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + reads.getAddress().getPort(),
                "--devflow.board.recurring.enabled=false"};
        owner = start("board", boardArguments);
        gatewayArguments = new String[] {authUrl, key};
        gateway = start("", authUrl, key, "--devflow.split.board-url=" + base(owner));
    }

    @AfterAll
    static void closeStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.stop(0);
        if (reads != null) reads.stop(0);
        HTTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        ACCESS_AVAILABLE.set(true);
        SESSION_REVOKED.set(false);
        MEMBER_READS_AVAILABLE.set(true);
        UNANSWERED.set(null);
        MEMBER_READS.clear();
        // A schedule left due by one test must not run in the next.
        jdbc.update("UPDATE board_recurring_tasks SET enabled = false");
    }

    /** 100 is what one poll looks at. The healthy schedule is due later than all that Auth gives no answer about. */
    @ParameterizedTest
    @ValueSource(ints = {99, 100, 101, 250})
    void schedulesThatKeepFailingDoNotHideALaterOne(int stuck) throws Exception {
        for (int left = stuck, n = 0; left > 0; left -= 30, n++) {
            var board = board(FOREIGN_USER, "Stuck " + n, FOREIGN_WORKSPACE);
            jdbc.update("""
                    INSERT INTO board_recurring_tasks (board_id, column_id, title, cadence, interval_value, next_run_at,
                        enabled, created_by)
                    SELECT ?, ?, 'stuck ' || i, 'DAILY', 1, now() - interval '2 hours', true, ? FROM generate_series(1, ?) i
                    """, board.id(), board.column(), FOREIGN_USER, Math.min(30, left));
        }
        UUID admin = admin();
        var active = board(admin, "Healthy");
        createSchedule(active, admin, Map.of("title", "Healthy", "nextRunAt", hoursAgo(1)));
        UNANSWERED.set(FOREIGN_USER.toString());
        for (int poll = 0; poll <= stuck / 100; poll++) scheduler(owner).runDueNow();
        assertThat(tasks(active.column())).isEqualTo(1);

        // Auth is back: each slot that was put off is made up for once, whatever the cursor and other polls did.
        UNANSWERED.set(null);
        try (var polls = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 2 * (stuck / 25 + 2); round++) {
                if (round % 2 == 0) polls.submit(() -> scheduler(owner).runDueNow());
                else scheduler(owner).runDueNow();
            }
        }
        for (int poll = 0; poll < 3; poll++) scheduler(owner).runDueNow();
        assertThat(count("SELECT count(*) FROM board_recurring_tasks WHERE created_by=? AND enabled AND next_run_at <= now()",
                FOREIGN_USER)).isZero();
        assertThat(count("""
                SELECT count(*) FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE b.workspace_id=? AND t.title LIKE 'stuck %'
                """, FOREIGN_WORKSPACE)).isEqualTo(stuck);
        assertThat(tasks(active.column())).isEqualTo(1);
        jdbc.update("DELETE FROM boards WHERE workspace_id=?", FOREIGN_WORKSPACE);
    }

    @Test
    void schedulesThatWerePutOffComeBeforeThoseThatBecameDueSince() throws Exception {
        UUID admin = admin();
        var late = board(FOREIGN_USER, "Put off", FOREIGN_WORKSPACE);
        var active = board(admin, "Busy");
        Instant now = Instant.now();
        schedules(late, FOREIGN_USER, "stuck", 5, now.minus(Duration.ofMinutes(120)));
        schedules(active, admin, "first", 30, now.minus(Duration.ofMinutes(60)));
        schedules(active, admin, "second", 60, now.minus(Duration.ofMinutes(40)));
        UNANSWERED.set(FOREIGN_USER.toString());
        assertThat(scheduler(owner).runDueNow(now.minus(Duration.ofMinutes(50)))).isEqualTo(25);
        assertThat(tasks(late.column())).isZero();

        UNANSWERED.set(null);
        assertThat(scheduler(owner).runDueNow(now)).isEqualTo(25);
        assertThat(tasks(late.column())).isEqualTo(5);
        jdbc.update("DELETE FROM boards WHERE id IN (?, ?)", late.id(), active.id());
        scheduler(owner).runDueNow(now);
    }

    private static void schedules(Board board, UUID author, String title, int number, Instant due) {
        jdbc.update("""
                INSERT INTO board_recurring_tasks (board_id, column_id, title, cadence, interval_value, next_run_at,
                    enabled, created_by)
                SELECT ?, ?, ? || ' ' || i, 'DAILY', 1, ?, true, ? FROM generate_series(1, ?) i
                """, board.id(), board.column(), title, java.sql.Timestamp.from(due), author, number);
    }

    @Test
    void onlyTheFourServedJobsAreScheduled() {
        var processor = owner.getBean(ScheduledAnnotationBeanPostProcessor.class);
        assertThat(processor.getScheduledTasks().stream().map(Object::toString))
                .containsExactlyInAnyOrder(
                        "io.devflow.board.internal.BoardRecurringTaskScheduler.pollDueSchedules",
                        "io.devflow.board.internal.BoardDraftSaveService.scheduledPurgeExpiredReceipts",
                        "io.devflow.board.internal.AttachmentDeletionWorker.scheduledProcessDue",
                        "io.devflow.board.internal.AttachmentDeletionWorker.scheduledSweepExpiredPending");
        var scheduler = owner.getBean(ThreadPoolTaskScheduler.class);
        // One for a delete that waits for storage, one for everything else.
        assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(2);
    }

    @Test
    void theSchedulerThreadRunsDueSchedulesSurvivesAFailureAndStopsCleanly() throws Exception {
        UUID admin = admin();
        var board = board(admin, "Scheduled");
        createSchedule(board, admin, Map.of("title", "From the job", "nextRunAt", hoursAgo(1)));
        var arguments = new ArrayList<>(Arrays.asList(boardArguments));
        arguments.set(3, "--devflow.board.recurring.enabled=true");
        arguments.add("--devflow.board.recurring.poll-interval=PT0.2S");
        var second = start("board", arguments.toArray(String[]::new));
        var scheduler = second.getBean(ThreadPoolTaskScheduler.class);
        try {
            await(() -> tasks(board.column()) == 1);
            var runs = new AtomicInteger();
            var thread = new ArrayList<String>();
            var failing = scheduler.scheduleWithFixedDelay(() -> {
                if (runs.incrementAndGet() == 1) thread.add(Thread.currentThread().getName());
                throw new IllegalStateException("Job failure");
            }, java.time.Duration.ofMillis(20));
            await(() -> runs.get() >= 3);
            failing.cancel(false);
            assertThat(thread).singleElement().asString().startsWith("board-job-");
            // The recurring job still runs after the failures.
            createSchedule(board, admin, Map.of("title", "After the failure", "nextRunAt", hoursAgo(1)));
            await(() -> tasks(board.column()) == 2);
        } finally {
            second.close();
        }
        assertThat(scheduler.getScheduledThreadPoolExecutor().isTerminated()).isTrue();
    }

    @Test
    void recurringRoutesKeepTheMonolithContract() throws Exception {
        UUID admin = admin();
        UUID member = UUID.randomUUID();
        UUID leaver = UUID.randomUUID();
        var board = board(admin, "Recurring contract");
        String catalog = board.path() + "/recurring-tasks";
        var daily = schedule(board, Map.of("title", "  Daily <standup>  "));

        reject("POST", catalog, member, daily, 403, "RECURRING_TASK_FORBIDDEN");
        reject("POST", catalog, admin, schedule(board, Map.of("title", "x", "cadence", "MONTHLY", "dayOfMonth", 31)),
                400, "INVALID_RECURRENCE_CONFIG");
        reject("POST", catalog, admin, schedule(board, Map.of("title", "x", "cadence", "WEEKLY")),
                400, "INVALID_RECURRENCE_CONFIG");
        GONE.add(leaver);
        reject("POST", catalog, admin, schedule(board, Map.of("title", "x", "assigneeId", leaver)),
                400, "INVALID_ASSIGNEE");
        reject("POST", catalog, admin, schedule(board, Map.of("title", "x", "columnId", UUID.randomUUID())),
                400, "INVALID_COLUMN");
        reject("POST", catalog, admin, schedule(board, Map.of("title", "x".repeat(70_000))),
                413, "PAYLOAD_TOO_LARGE");

        var response = call("POST", catalog, admin, daily, 201);
        var created = json(response);
        UUID id = UUID.fromString(created.path("id").asText());
        assertThat(response.headers().firstValue("Location")).contains(catalog + "/" + id);
        assertThat(created.path("title").asText()).isEqualTo("Daily <standup>");
        assertThat(created.path("enabled").asBoolean()).isTrue();
        assertThat(json(call("GET", catalog, member, null, 200))).hasSize(1);

        var patched = json(call("PATCH", catalog + "/" + id, admin,
                Map.of("enabled", false, "assigneeId", member), 200));
        assertThat(patched.path("enabled").asBoolean()).isFalse();
        assertThat(patched.path("assigneeId").asText()).isEqualTo(member.toString());
        reject("PATCH", catalog + "/" + id, admin, Map.of("assigneeId", leaver), 400, "INVALID_ASSIGNEE");
        reject("PATCH", catalog + "/" + id, admin, Map.of(), 400, "EMPTY_PATCH");
        reject("PATCH", catalog + "/" + id, member, Map.of("enabled", true), 403, "RECURRING_TASK_FORBIDDEN");
        reject("DELETE", catalog + "/" + id, member, null, 403, "RECURRING_TASK_FORBIDDEN");

        var foreign = board(FOREIGN_USER, "Foreign recurring", FOREIGN_WORKSPACE);
        UUID foreignSchedule = createSchedule(foreign, FOREIGN_USER, Map.of("title", "Theirs"));
        for (var request : List.of(List.of("GET", ""), List.of("POST", ""), List.of("PATCH", "/" + foreignSchedule),
                List.of("DELETE", "/" + foreignSchedule))) {
            String method = request.get(0);
            Object body = "POST".equals(method) || "PATCH".equals(method) ? daily : null;
            reject(method, foreign.path() + "/recurring-tasks" + request.get(1), admin, body,
                    404, "RESOURCE_NOT_FOUND");
            String own = catalog + (request.get(1).isEmpty() ? "" : "/" + id);
            send(method, own, null, body, Map.of(), 401);
            try {
                SESSION_REVOKED.set(true);
                call(method, own, admin, body, 401);
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(false);
                call(method, own, admin, body, 503);
            } finally {
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(true);
            }
        }
        // A schedule of another workspace is not reachable through an own board either.
        reject("PATCH", catalog + "/" + foreignSchedule, admin, Map.of("enabled", false), 404, "RESOURCE_NOT_FOUND");
        reject("DELETE", catalog + "/" + foreignSchedule, admin, null, 404, "RESOURCE_NOT_FOUND");
        assertThat(json(call("GET", catalog, admin, null, 200))).hasSize(1);
        assertThat(count("SELECT count(*) FROM board_recurring_tasks WHERE board_id=?", board.id())).isEqualTo(1);

        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board.id());
        reject("POST", catalog, admin, daily, 409, "BOARD_ARCHIVED");
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", board.id());
        call("DELETE", catalog + "/" + id, admin, null, 204);
        assertThat(json(call("GET", catalog, admin, null, 200))).isEmpty();
    }

    @Test
    void aDueRunCreatesOneTaskWithTheEventsAndHintsOfANormalCreation() throws Exception {
        UUID admin = admin();
        UUID assignee = UUID.randomUUID();
        var board = board(admin, "Due run");
        UUID bug = io.devflow.board.internal.BoardTaskTemplateService.builtInTemplateId(board.id(), "BUG");
        UUID schedule = createSchedule(board, admin, Map.of("title", "Triage", "templateId", bug,
                "assigneeId", assignee, "nextRunAt", hoursAgo(1)));
        MEMBER_READS.clear();

        assertThat(scheduler(owner).runDueNow()).isEqualTo(1);

        UUID task = jdbc.queryForObject("SELECT id FROM tasks WHERE column_id=?", UUID.class, board.column());
        assertThat(jdbc.queryForObject("SELECT assignee_id FROM tasks WHERE id=?", UUID.class, task)).isEqualTo(assignee);
        assertThat(count("SELECT count(*) FROM task_checklist_items WHERE task_id=?", task)).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM board_recurring_task_runs WHERE recurring_task_id=?", schedule)).isEqualTo(1);
        assertThat(nextRun(schedule)).isAfter(Instant.now());
        assertThat(jdbc.queryForList("SELECT event_type FROM split_transport_outbox WHERE aggregate_id=?",
                String.class, task)).containsExactlyInAnyOrder("task.created", "task.assigned");
        await(() -> HINTS.stream().anyMatch(hint -> hint.boardId().equals(board.id())
                && hint.type() == io.devflow.board.api.BoardMutationType.CARD_CREATED));
        assertThat(MEMBER_READS).contains("member/" + WORKSPACE + "/" + assignee, "member/" + WORKSPACE + "/" + admin);
        assertThat(scheduler(owner).runDueNow()).isZero();
        assertThat(tasks(board.column())).isEqualTo(1);
    }

    @Test
    void anAssigneeOrCreatorWhoLeftBehavesAsInTheMonolith() throws Exception {
        UUID admin = admin();
        UUID assignee = UUID.randomUUID();
        var board = board(admin, "Leavers");
        createSchedule(board, admin, Map.of("title", "Orphaned", "assigneeId", assignee, "nextRunAt", hoursAgo(1)));
        GONE.add(assignee);
        GONE.add(admin);

        assertThat(scheduler(owner).runDueNow()).isEqualTo(1);

        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=? AND assignee_id IS NULL", board.column()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT actor_id FROM board_audit_events WHERE resource_id =
                (SELECT id FROM tasks WHERE column_id=?)
                """, UUID.class, board.column())).isEqualTo(admin);
    }

    @Test
    void unavailableAuthSkipsTheRunWithoutMovingTheScheduleOn() throws Exception {
        UUID admin = admin();
        var board = board(admin, "Auth down");
        Instant due = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        UUID unassigned = createSchedule(board, admin, Map.of("title", "Unassigned", "nextRunAt", due.toString()));
        UUID assigned = createSchedule(board, admin, Map.of("title", "Assigned", "nextRunAt", due.toString(),
                "assigneeId", UUID.randomUUID()));
        MEMBER_READS_AVAILABLE.set(false);

        assertThat(scheduler(owner).runDueNow()).isZero();

        assertThat(tasks(board.column())).isZero();
        for (UUID schedule : List.of(unassigned, assigned)) {
            assertThat(nextRun(schedule)).isEqualTo(due);
            assertThat(count("SELECT count(*) FROM board_recurring_task_runs WHERE recurring_task_id=?", schedule))
                    .isZero();
        }
        MEMBER_READS_AVAILABLE.set(true);
        assertThat(scheduler(owner).runDueNow()).isEqualTo(2);
        assertThat(tasks(board.column())).isEqualTo(2);
    }

    @Test
    void oneUnansweredScheduleDoesNotStopOthersAndLeavesNoDecisionBehind() throws Exception {
        UUID admin = admin();
        UUID unknown = UUID.randomUUID();
        var board = board(admin, "Partial answer");
        UUID stuck = createSchedule(board, admin, Map.of("title", "Stuck", "assigneeId", unknown,
                "nextRunAt", hoursAgo(2)));
        createSchedule(board, admin, Map.of("title", "Healthy", "nextRunAt", hoursAgo(1)));
        Instant due = nextRun(stuck);
        UNANSWERED.set(unknown.toString());
        var skipped = owner.getBean(io.micrometer.core.instrument.MeterRegistry.class)
                .counter("devflow.board.recurring.runs", "outcome", "skipped_unavailable");
        double before = skipped.count();

        assertThat(scheduler(owner).runDueNow()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT title FROM tasks WHERE column_id=?", String.class, board.column()))
                .containsExactly("Healthy");
        assertThat(nextRun(stuck)).isEqualTo(due);
        assertThat(skipped.count()).isEqualTo(before + 1);
        // This thread ran the job. A later question on it must not be answered from that run.
        var question = new WorkspaceMembershipCheckRequestedEvent(UUID.randomUUID(), admin, WORKSPACE);
        owner.publishEvent(question);
        assertThat(question.responseCount()).isZero();
    }

    @Test
    void archivedBoardsAreSkippedAndDoNotStarveOthers() throws Exception {
        UUID admin = admin();
        var archived = board(admin, "Archived flood");
        var active = board(admin, "Still running");
        for (int index = 0; index < 26; index++) {
            jdbc.update("""
                    INSERT INTO board_recurring_tasks (board_id, column_id, title, cadence, interval_value,
                        next_run_at, enabled, created_by)
                    VALUES (?, ?, ?, 'DAILY', 1, now() - interval '12 days', true, ?)
                    """, archived.id(), archived.column(), "Archived " + index, admin);
        }
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", archived.id());
        createSchedule(active, admin, Map.of("title", "Unstarved", "nextRunAt", hoursAgo(1)));

        assertThat(scheduler(owner).runDueNow()).isEqualTo(1);

        assertThat(tasks(active.column())).isEqualTo(1);
        assertThat(tasks(archived.column())).isZero();
    }

    @Test
    void twoSchedulersCreateOneTaskForOneSlot() throws Exception {
        UUID admin = admin();
        var board = board(admin, "Two schedulers");
        Instant due = Instant.parse("2026-12-10T09:00:00Z");
        Instant clock = Instant.parse("2026-12-13T10:00:00Z");
        UUID schedule = createSchedule(board, admin, Map.of("title", "Once", "nextRunAt", due.toString()));
        var second = start("board", boardArguments);
        var pool = Executors.newFixedThreadPool(4);
        try {
            var ready = new CountDownLatch(4);
            var go = new CountDownLatch(1);
            var runs = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int index = 0; index < 4; index++) {
                var scheduler = scheduler(index % 2 == 0 ? owner : second);
                runs.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return scheduler.runDueNow(clock);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            int created = 0;
            for (var run : runs) created += run.get(30, TimeUnit.SECONDS);
            assertThat(created).isEqualTo(1);
            assertThat(tasks(board.column())).isEqualTo(1);

            // A retry of the same slot, as after a crash, is recognised by its receipt.
            jdbc.update("UPDATE board_recurring_tasks SET next_run_at = ? WHERE id = ?", Timestamp.from(due), schedule);
            assertThat(scheduler(second).runDueNow(clock)).isZero();
            assertThat(tasks(board.column())).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM board_recurring_task_runs WHERE recurring_task_id=?", schedule))
                    .isEqualTo(1);
            assertThat(nextRun(schedule)).isAfter(clock);
        } finally {
            pool.shutdownNow();
            second.close();
        }
    }

    @Test
    void aDaylightSavingChangeDoesNotMoveAUtcSchedule() throws Exception {
        UUID admin = admin();
        var board = board(admin, "Clock change");
        var zone = TimeZone.getDefault();
        try {
            // Europe moves its clocks on 28 March 2027. Schedules are stored and advanced in UTC.
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"));
            UUID daily = createSchedule(board, admin, Map.of("title", "Daily", "nextRunAt", "2027-03-27T08:30:00Z"));
            UUID weekly = createSchedule(board, admin, Map.of("title", "Weekly", "cadence", "WEEKLY", "dayOfWeek", 7,
                    "nextRunAt", "2027-03-21T08:30:00Z"));
            assertThat(scheduler(owner).runDueNow(Instant.parse("2027-03-28T09:00:00Z"))).isEqualTo(2);
            assertThat(nextRun(daily)).isEqualTo(Instant.parse("2027-03-29T08:30:00Z"));
            assertThat(nextRun(weekly)).isEqualTo(Instant.parse("2027-04-04T08:30:00Z"));
        } finally {
            TimeZone.setDefault(zone);
        }
    }

    @Test
    void aDraftIsSavedOncePerKeyAcrossRetriesRacesAndARestart() throws Exception {
        UUID member = UUID.randomUUID();
        String path = "/api/v1/workspaces/" + WORKSPACE + "/boards/from-draft";
        UUID key = UUID.randomUUID();
        var draft = draft("Mobile App v1", "Sign in");

        var first = draftCall(path, member, draft, key, 201);
        var saved = json(first);
        UUID board = UUID.fromString(saved.path("id").asText());
        assertThat(first.headers().firstValue("Location")).contains("/api/v1/boards/" + board);
        assertThat(saved.path("workspaceId").asText()).isEqualTo(WORKSPACE.toString());
        assertThat(saved.path("columns")).hasSize(2);
        assertThat(count("""
                SELECT count(*) FROM split_transport_outbox WHERE event_type='task.created' AND aggregate_id IN
                (SELECT t.id FROM tasks t JOIN columns c ON c.id=t.column_id WHERE c.board_id=?)
                """, board)).isEqualTo(2);
        assertThat(json(draftCall(path, member, draft, key, 200)).path("id").asText()).isEqualTo(board.toString());
        assertThat(json(draftCall(path, member, draft("Other", "Sign in"), key, 409)).path("code").asText())
                .isEqualTo("IDEMPOTENCY_KEY_CONFLICT");

        UUID raced = UUID.randomUUID();
        var body = JSON.writeValueAsString(draft("Raced", "Once"));
        var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int index = 0; index < 4; index++) {
            requests.add(HTTP.sendAsync(request(gateway, "POST", path, member, body,
                    Map.of("Idempotency-Key", raced.toString())), HttpResponse.BodyHandlers.ofString()));
        }
        var answers = requests.stream().map(CompletableFuture::join).toList();
        assertThat(answers).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 200, 200, 200);
        assertThat(answers.stream().map(answer -> read(answer).path("id").asText()).distinct()).hasSize(1);
        assertThat(boards("Raced")).isEqualTo(1);

        var secondOwner = start("board", boardArguments);
        var secondGateway = start("", gatewayArguments[0], gatewayArguments[1],
                "--devflow.split.board-url=" + base(secondOwner));
        try {
            var replay = HTTP.send(request(secondGateway, "POST", path, member, JSON.writeValueAsString(draft),
                    Map.of("Idempotency-Key", key.toString())), HttpResponse.BodyHandlers.ofString());
            assertThat(replay.statusCode()).isEqualTo(200);
            assertThat(json(replay).path("id").asText()).isEqualTo(board.toString());
        } finally {
            secondGateway.close();
            secondOwner.close();
        }
        assertThat(boards("Mobile App v1")).isEqualTo(1);
    }

    @Test
    void draftSavingValidatesAndFailsClosed() throws Exception {
        UUID member = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        GONE.add(outsider);
        String path = "/api/v1/workspaces/" + WORKSPACE + "/boards/from-draft";
        var draft = draft("Refused draft", "Task");

        assertThat(json(send("POST", path, member, draft, Map.of("Idempotency-Key", "not-a-uuid"), 400))
                .path("code").asText()).isEqualTo("VALIDATION_ERROR");
        reject("POST", path, member, Map.of("name", "Refused draft", "columns", List.of(), "tasks", List.of()),
                400, "VALIDATION_FAILED");
        reject("POST", path, outsider, draft, 403, "WORKSPACE_ACCESS_DENIED");
        reject("POST", path, FOREIGN_USER, draft, 403, "WORKSPACE_ACCESS_DENIED");
        reject("POST", "/api/v1/workspaces/" + FOREIGN_WORKSPACE + "/boards/from-draft", member, draft,
                403, "WORKSPACE_ACCESS_DENIED");
        send("POST", path, null, draft, Map.of(), 401);
        try {
            SESSION_REVOKED.set(true);
            call("POST", path, member, draft, 401);
            SESSION_REVOKED.set(false);
            ACCESS_AVAILABLE.set(false);
            call("POST", path, member, draft, 503);
        } finally {
            SESSION_REVOKED.set(false);
            ACCESS_AVAILABLE.set(true);
        }
        assertThat(boards("Refused draft")).isZero();

        // Without a key every save is a new board.
        call("POST", path, member, draft, 201);
        call("POST", path, member, draft, 201);
        assertThat(boards("Refused draft")).isEqualTo(2);

        // The largest accepted draft, in three-byte characters, stays far inside the gateway's 1 MiB body limit.
        var tasks = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < 12; index++) {
            tasks.add(Map.of("title", "\u6F22".repeat(200), "description", "\u6F22".repeat(1_000),
                    "columnIndex", index % 2));
        }
        var largest = new LinkedHashMap<String, Object>(draft);
        largest.put("tasks", tasks);
        assertThat(JSON.writeValueAsBytes(largest).length).isBetween(40_000, 100_000);
        call("POST", path, member, largest, 201);
    }

    @Test
    void theReceiptPurgeRemovesOnlyExpiredReceipts() throws Exception {
        UUID member = UUID.randomUUID();
        String path = "/api/v1/workspaces/" + WORKSPACE + "/boards/from-draft";
        UUID live = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        draftCall(path, member, draft("Live receipt", "Task"), live, 201);
        draftCall(path, member, draft("Expired receipt", "Task"), expired, 201);
        jdbc.update("""
                UPDATE board_draft_save_receipts SET created_at = now() - interval '2 days',
                    expires_at = now() - interval '1 day' WHERE idempotency_key = ?
                """, expired);

        owner.getBean(BoardDraftSaveService.class).scheduledPurgeExpiredReceipts();

        assertThat(count("SELECT count(*) FROM board_draft_save_receipts WHERE idempotency_key=?", expired)).isZero();
        assertThat(count("SELECT count(*) FROM board_draft_save_receipts WHERE idempotency_key=?", live)).isEqualTo(1);
    }

    private record Board(UUID id, UUID column) {
        String path() {
            return "/api/v1/boards/" + id;
        }
    }

    private static UUID admin() {
        UUID admin = UUID.randomUUID();
        ROLES.put(admin, "ADMIN");
        return admin;
    }

    private static Board board(UUID actor, String name) throws Exception {
        return board(actor, name, WORKSPACE);
    }

    private static Board board(UUID actor, String name, UUID workspace) throws Exception {
        UUID board = id(json(call("POST", "/api/v1/boards", actor, Map.of("workspaceId", workspace, "name", name), 201)));
        UUID column = id(json(call("POST", "/api/v1/boards/" + board + "/columns", actor,
                Map.of("name", "To do", "statusCategory", "TODO"), 201)));
        return new Board(board, column);
    }

    private static Map<String, Object> schedule(Board board, Map<String, Object> overrides) {
        var request = new LinkedHashMap<String, Object>(Map.of(
                "columnId", board.column(), "cadence", "DAILY", "intervalValue", 1));
        request.putAll(overrides);
        return request;
    }

    private static UUID createSchedule(Board board, UUID actor, Map<String, Object> overrides) throws Exception {
        return id(json(call("POST", board.path() + "/recurring-tasks", actor, schedule(board, overrides), 201)));
    }

    private static Map<String, Object> draft(String name, String title) {
        return Map.of("name", name,
                "columns", List.of(Map.of("name", "Backlog", "statusCategory", "TODO"),
                        Map.of("name", "Done", "statusCategory", "DONE")),
                "tasks", List.of(Map.of("title", title, "columnIndex", 0), Map.of("title", "Second", "columnIndex", 1)));
    }

    private static BoardRecurringTaskScheduler scheduler(ServletWebServerApplicationContext context) {
        return context.getBean(BoardRecurringTaskScheduler.class);
    }

    private static String hoursAgo(int hours) {
        return Instant.now().minus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static Instant nextRun(UUID schedule) {
        return jdbc.queryForObject("SELECT next_run_at FROM board_recurring_tasks WHERE id=?",
                Timestamp.class, schedule).toInstant();
    }

    private static long tasks(UUID column) {
        return count("SELECT count(*) FROM tasks WHERE column_id=?", column);
    }

    private static long boards(String name) {
        return jdbc.queryForObject("SELECT count(*) FROM boards WHERE name=?", Long.class, name);
    }

    private static long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }

    private static UUID id(JsonNode body) {
        return UUID.fromString(body.path("id").asText());
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(50);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static HttpRequest request(ServletWebServerApplicationContext server, String method, String path,
            UUID actor, String body, Map<String, String> headers) {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path)).method(method,
                body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (actor != null) request.header("Authorization", "Bearer " + actor);
        if (body != null) request.header("Content-Type", "application/json");
        headers.forEach(request::header);
        return request.build();
    }

    private static HttpResponse<String> send(String method, String path, UUID actor, Object body,
            Map<String, String> headers, int status) throws Exception {
        var response = HTTP.send(request(gateway, method, path, actor,
                body == null ? null : JSON.writeValueAsString(body), headers), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s %s", method, path, response.body()).isEqualTo(status);
        return response;
    }

    private static HttpResponse<String> call(String method, String path, UUID actor, Object body, int status)
            throws Exception {
        return send(method, path, actor, body, Map.of(), status);
    }

    private static HttpResponse<String> draftCall(String path, UUID actor, Object draft, UUID key, int status)
            throws Exception {
        return send("POST", path, actor, draft, Map.of("Idempotency-Key", key.toString()), status);
    }

    private static void reject(String method, String path, UUID actor, Object body, int status, String code)
            throws Exception {
        assertThat(json(call(method, path, actor, body, status)).path("code").asText()).isEqualTo(code);
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static JsonNode read(HttpResponse<String> response) {
        try {
            return json(response);
        } catch (IOException invalid) {
            throw new java.io.UncheckedIOException(invalid);
        }
    }

    private static String base(ServletWebServerApplicationContext server) {
        return "http://127.0.0.1:" + server.getWebServer().getPort();
    }

    private static ServletWebServerApplicationContext start(String service, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            if (service.equals("board")) {
                BoardApplication.registerRest(runtime, beans);
                beans.registerSingleton("testHintSink", (BoardMutationHintSink) HINTS::add);
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            String caller = headers.getFirst(RequestSignature.CALLER);
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(KEY, caller, received)) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            if (SESSION_REVOKED.get() && !"gateway".equals(caller)) {
                respond(exchange, 401, Map.of("code", "SESSION_REVOKED"));
                return;
            }
            UUID actor = UUID.fromString(headers.getFirst("Authorization").substring("Bearer ".length()));
            UUID membership = actor.equals(FOREIGN_USER) ? FOREIGN_WORKSPACE : WORKSPACE;
            String role = actor.equals(OWNER_USER) || actor.equals(FOREIGN_USER)
                    ? "OWNER" : ROLES.getOrDefault(actor, "MEMBER");
            String expires = Instant.now().plusSeconds(3).toString();
            var fields = path.split("/");
            if (fields.length > 5 && path.startsWith("/internal/auth/workspaces/")) {
                if (!ACCESS_AVAILABLE.get()) {
                    respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                    return;
                }
                if (GONE.contains(actor) || !membership.toString().equals(fields[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                Object decision = "members".equals(fields[5])
                        ? Map.of("actorUserId", actor, "expiresAt", expires, "members",
                                Arrays.stream(fields[6].split(",")).collect(Collectors.toMap(id -> id,
                                        id -> !GONE.contains(UUID.fromString(id)))))
                        : Map.of("actorUserId", actor, "expiresAt", expires, "role", role);
                respond(exchange, 200, decision);
            } else if ("/internal/auth/me/workspaces".equals(path)) {
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires,
                        "workspaces", List.of(Map.of("id", membership, "name", "Development", "role", role))));
            } else {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
