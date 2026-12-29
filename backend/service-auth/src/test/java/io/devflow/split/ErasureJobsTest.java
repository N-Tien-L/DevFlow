package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.split.ErasureCalls.Answer;
import io.devflow.split.ErasureCalls.Subject;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** The coordinator of an erasure: every service twice, whatever stops in between. */
@ExtendWith(OutputCaptureExtension.class)
class ErasureJobsTest {
    private static final List<String> ALL = List.of("board", "gitci", "ai", "notification");
    private static final Duration DELAY = Duration.ofMinutes(3);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transactions;

    private final UUID subject = UUID.randomUUID();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final TestClock clock = new TestClock();
    private final ErasureJobs jobs = jobs((participant, kind, id, timeout) -> answer(participant, Answer.ERASED));

    @BeforeAll
    static void migrate() {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        transactions = new TransactionTemplate(new DataSourceTransactionManager(data));
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE split_erasure_jobs, workspace_erasure_receipts CASCADE");
    }

    @Test
    void aJobCommitsOnlyWithTheDeletion() {
        assertThatThrownBy(() -> jobs.workspace(subject)).isInstanceOf(IllegalStateException.class);
        transactions.executeWithoutResult(status -> {
            jobs.workspace(subject);
            jobs.user(subject);
            status.setRollbackOnly();
        });
        assertThat(count("split_erasure_jobs")).isZero();
        assertThat(count("split_erasure_steps")).isZero();
    }

    @Test
    void theReceiptFollowsTheSecondPassOfAllFourServices() throws Exception {
        store(Subject.WORKSPACE);
        runAll(jobs);
        assertThat(calls).containsExactlyElementsOf(ALL);
        clock.advance(DELAY.minusSeconds(1));
        assertThat(runAll(jobs)).as("too early for the second pass").isZero();
        clock.advance(Duration.ofSeconds(1));
        for (String participant : ALL.subList(0, 3)) assertThat(jobs.runOne(participant)).isTrue();
        assertThat(count("workspace_erasure_receipts")).as("one service is still missing").isZero();
        assertThat(count("split_erasure_jobs")).isEqualTo(1);

        assertThat(jobs.runOne("notification")).isTrue();

        assertThat(calls).hasSize(8);
        assertThat(count("split_erasure_jobs")).isZero();
        assertThat(count("split_erasure_steps")).isZero();
        var receipt = jdbc.queryForMap("SELECT * FROM workspace_erasure_receipts");
        assertThat(receipt).containsOnlyKeys("id", "erased_on_utc", "action", "expires_at", "created_at")
                .containsEntry("action", "WORKSPACE_DELETED");
        assertThat(receipt.get("erased_on_utc")).hasToString(clock.instant().toString().substring(0, 10));
        assertThat(((java.sql.Timestamp) receipt.get("expires_at")).toInstant())
                .isEqualTo(clock.instant().plus(Duration.ofDays(90)));
        assertThat(receipt.toString()).doesNotContain(subject.toString());
    }

    @Test
    void anAccountNeedsBoardGitCiAndNotificationAndLeavesNoReceipt() throws Exception {
        store(Subject.USER);
        assertThat(runAll(jobs)).isEqualTo(3);
        clock.advance(DELAY);
        assertThat(runAll(jobs)).isEqualTo(3);
        assertThat(calls).containsExactly("board", "gitci", "notification", "board", "gitci", "notification");
        assertThat(count("split_erasure_jobs")).isZero();
        assertThat(count("workspace_erasure_receipts")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"board", "gitci", "ai", "notification"})
    void aStoppedServiceHoldsUpNoOtherAndFollowsAfterItsRestart(String stopped, CapturedOutput output) throws Exception {
        var down = new boolean[] {true};
        var jobs = jobs((participant, kind, id, timeout) -> {
            if (down[0] && participant.equals(stopped)) throw new IllegalStateException("no answer for " + id);
            return answer(participant, Answer.ERASED);
        });
        store(Subject.WORKSPACE);
        for (int hour = 0; hour < 12; hour++) {
            runAll(jobs);
            assertThat(jobs.runOne(stopped)).as("retried without a pause").isFalse();
            clock.advance(ErasureJobs.MAX_RETRY_DELAY);
        }
        for (String participant : ALL) {
            assertThat(calls.stream().filter(participant::equals)).hasSize(participant.equals(stopped) ? 0 : 2);
        }
        assertThat(count("split_erasure_jobs")).isEqualTo(1);
        assertThat(count("workspace_erasure_receipts")).isZero();
        assertThat(output).contains(stopped + " has not erased a deleted workspace yet, attempt 12")
                .doesNotContain(subject.toString());

        down[0] = false;
        assertThat(jobs.runOne(stopped)).isTrue();
        clock.advance(DELAY);
        assertThat(jobs.runOne(stopped)).isTrue();
        assertThat(count("split_erasure_jobs")).isZero();
        assertThat(count("workspace_erasure_receipts")).isEqualTo(1);
    }

    @Test
    void aFailureOfItsOwnDatabaseIsLoggedWithTheSqlStateOnly(CapturedOutput output) throws Exception {
        var missing = new DriverManagerDataSource(POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(),
                "/no_such_database"), POSTGRES.getUsername(), POSTGRES.getPassword());
        var broken = new ErasureJobs(missing, (participant, kind, id, timeout) -> Answer.ERASED, clock, DELAY, meters);
        try (broken) {
            broken.start();
            for (int i = 0; i < 100 && !output.getOut().contains("Erasure jobs for ai are unavailable"); i++) {
                Thread.sleep(100);
            }
        }
        assertThat(output).contains("Erasure jobs for ai are unavailable: PSQLException (SQLState 3D000)")
                .doesNotContain("no_such_database");
    }

    /** Auth dies before the call leaves it, or after the service has already erased everything. */
    @ParameterizedTest
    @CsvSource({"board,1,true", "board,1,false", "board,2,true", "board,2,false", "gitci,1,false", "gitci,2,true",
            "ai,1,true", "ai,2,false", "notification,1,false", "notification,2,true", "notification,2,false"})
    void anotherAuthContinuesAfterACrash(String at, int pass, boolean beforeTheCall) throws Exception {
        store(Subject.WORKSPACE);
        if (pass == 2) {
            runAll(jobs);
            clock.advance(DELAY);
        }
        var dying = jobs((participant, kind, id, timeout) -> {
            if (!participant.equals(at)) return answer(participant, Answer.ERASED);
            if (!beforeTheCall) answer(participant, Answer.ERASED);
            throw new Killed();
        });
        for (String participant : ALL) {
            if (participant.equals(at)) assertThatThrownBy(() -> dying.runOne(at)).isInstanceOf(Killed.class);
            else dying.runOne(participant);
        }
        assertThat(count("workspace_erasure_receipts")).isZero();

        assertThat(jobs.runOne(at)).as("the lease still holds").isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(jobs.runOne(at)).isTrue();
        clock.advance(DELAY);
        runAll(jobs);

        assertThat(count("split_erasure_jobs")).isZero();
        assertThat(count("workspace_erasure_receipts")).isEqualTo(1);
    }

    @Test
    void aServiceWithFilesLeftIsAskedAgainBeforeTheReceipt() throws Exception {
        var pending = jobs((participant, kind, id, timeout) -> answer(participant,
                "board".equals(participant) ? Answer.PENDING : Answer.ERASED));
        store(Subject.WORKSPACE);
        assertThat(runAll(pending)).isEqualTo(4);
        clock.advance(DELAY);
        assertThat(runAll(pending)).as("files left do not delay the second pass").isEqualTo(4);
        assertThat(count("workspace_erasure_receipts")).isZero();
        assertThat(count("split_erasure_jobs")).isEqualTo(1);
        clock.advance(ErasureJobs.retryDelay(1));
        assertThat(jobs.runOne("board")).isTrue();
        assertThat(count("workspace_erasure_receipts")).isEqualTo(1);
    }

    @Test
    void twoWorkersNeverShareAStepAndALateOneChangesNothing() throws Exception {
        store(Subject.WORKSPACE);
        var other = jobs((participant, kind, id, timeout) -> answer(participant, Answer.ERASED));
        var slow = jobs((participant, kind, id, timeout) -> {
            try {
                assertThat(other.runOne(participant)).as("the step is leased").isFalse();
                clock.advance(Duration.ofMinutes(1));
                assertThat(other.runOne(participant)).as("the lease is over").isTrue();
            } catch (java.sql.SQLException failed) {
                throw new IllegalStateException(failed);
            }
            return answer(participant, Answer.ERASED);
        });
        assertThat(slow.runOne("board")).isTrue();
        assertThat(jdbc.queryForObject("SELECT passes FROM split_erasure_steps WHERE participant='board'", Integer.class))
                .as("the late confirmation counts for nothing").isEqualTo(1);
    }

    @Test
    void theLastTwoServicesCanConfirmAtTheSameTime() throws Exception {
        for (int round = 0; round < 10; round++) {
            clean();
            store(Subject.WORKSPACE);
            runAll(jobs);
            clock.advance(DELAY);
            jobs.runOne("gitci");
            jobs.runOne("ai");
            var together = new CyclicBarrier(2);
            var racing = jobs((participant, kind, id, timeout) -> {
                try {
                    together.await(5, TimeUnit.SECONDS);
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
                return Answer.ERASED;
            });
            var board = CompletableFuture.supplyAsync(() -> run(racing, "board"));
            var notification = CompletableFuture.supplyAsync(() -> run(racing, "notification"));
            assertThat(board.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(notification.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(count("split_erasure_jobs")).isZero();
            assertThat(count("workspace_erasure_receipts")).isEqualTo(1);
        }
    }

    @Test
    void metricsShowHowManyJobsAreOpenAndHowOldTheyAre() throws Exception {
        jobs.measure();
        assertThat(gauge("devflow.split.erasure.jobs.open")).isZero();
        assertThat(gauge("devflow.split.erasure.jobs.oldest.age")).isZero();
        store(Subject.WORKSPACE);
        clock.advance(Duration.ofMinutes(10));
        jobs.measure();
        assertThat(gauge("devflow.split.erasure.jobs.open")).isEqualTo(1);
        assertThat(gauge("devflow.split.erasure.jobs.oldest.age")).isEqualTo(600);
        runAll(jobs);
        assertThat(meters.counter("devflow.split.erasure.calls", "participant", "ai", "result", "confirmed").count())
                .isEqualTo(1);
    }

    private double gauge(String name) {
        return meters.get(name).gauge().value();
    }

    private ErasureJobs jobs(ErasureJobs.Call call) {
        return new ErasureJobs(jdbcSource(), call, clock, DELAY, meters);
    }

    private static javax.sql.DataSource jdbcSource() {
        return jdbc.getDataSource();
    }

    private Answer answer(String participant, Answer answer) {
        calls.add(participant);
        return answer;
    }

    private void store(Subject kind) {
        transactions.executeWithoutResult(status -> {
            if (kind == Subject.WORKSPACE) jobs.workspace(subject);
            else jobs.user(subject);
        });
    }

    private static int runAll(ErasureJobs jobs) throws Exception {
        int done = 0;
        for (String participant : ALL) if (jobs.runOne(participant)) done++;
        return done;
    }

    private static boolean run(ErasureJobs jobs, String participant) {
        try {
            return jobs.runOne(participant);
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static final class Killed extends Error {
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        void advance(Duration time) {
            now = now.plus(time);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
