package io.devflow.ai.internal.outcome;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The parts that need a slow or failing database, or another day. */
class AnswerOutcomesTest {

    private static final Instant NOW = Instant.parse("2026-12-29T03:40:00Z");

    private final UUID workspace = UUID.randomUUID();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DriverManagerDataSource data =
            new DriverManagerDataSource("jdbc:h2:mem:outcomes-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
    private final JdbcTemplate jdbc = new JdbcTemplate(data);

    @BeforeEach
    void createTable() {
        jdbc.execute("""
                CREATE TABLE ai_answer_outcomes (id UUID PRIMARY KEY, workspace_id UUID NOT NULL,
                    feature VARCHAR(32) NOT NULL, model VARCHAR(255) NOT NULL, outcome VARCHAR(16) NOT NULL,
                    shown_at TIMESTAMP WITH TIME ZONE NOT NULL, reported_at TIMESTAMP WITH TIME ZONE)
                """);
    }

    @AfterEach
    void close() {
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void aStuckRecordCostsTheAnswerAtMostASecondAndLeavesNoRow() throws Exception {
        var stuck = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var outcomes = outcomes(true, ignored -> {
            // Like a database lock, this does not end when the caller gives up.
            boolean open = false;
            while (!open) {
                try {
                    open = stuck.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException goOn) {
                    // Wait on.
                }
            }
            finished.countDown();
        });
        long start = System.nanoTime();

        UUID id = outcomes.shown(AiFeature.SUGGESTED_FIX, workspace, "model");

        assertThat(id).isNull();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1_900));
        assertThat(count("lost")).isEqualTo(1);
        stuck.countDown();
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);
        assertThat(rows()).isZero();
    }

    @Test
    void aRefusedRecordIsCountedAndTheNextOneWorks() {
        var refuse = new java.util.concurrent.atomic.AtomicBoolean(true);
        var outcomes = outcomes(true, ignored -> {
            if (refuse.get()) {
                throw new IllegalStateException("Workspace erased");
            }
        });

        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, workspace, "model")).isNull();
        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, workspace, null)).isNull();
        assertThat(rows()).isZero();
        refuse.set(false);
        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, workspace, null)).as("no model name").isNull();
        assertThat(outcomes.shown(AiFeature.AI_CHECKLIST, workspace, "model")).isNotNull();

        assertThat(count("lost")).isEqualTo(3);
        assertThat(count("shown")).isEqualTo(1);
    }

    @Test
    void anExpiredRecordTakesNoReportAndIsPurgedAlsoWhileTheRecordIsOff() {
        UUID expired = row(NOW.minus(Duration.ofDays(90)).minusSeconds(1));
        UUID last = row(NOW.minus(Duration.ofDays(90)).plusSeconds(1));
        var outcomes = outcomes(true, ignored -> { });
        UUID user = UUID.randomUUID();

        assertNotFound(outcomes, user, expired);
        outcomes.report(user, workspace, last, "REJECTED");
        outcomes.report(user, workspace, last, "REJECTED");
        assertThat(count("rejected")).as("a repeated report counts once").isEqualTo(1);

        var off = outcomes(false, ignored -> { });
        assertNotFound(off, user, last);
        assertThat(off.shown(AiFeature.SUGGESTED_FIX, workspace, "model")).isNull();
        assertThat(off.longestDelay()).isZero();
        assertThat(off.purgeExpired(NOW)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT id FROM ai_answer_outcomes", UUID.class)).isEqualTo(last);
    }

    @Test
    void anUnreadableDatabaseIsUnavailableAndNotUnknown() {
        jdbc.execute("DROP TABLE ai_answer_outcomes");

        assertThatThrownBy(() -> outcomes(true, ignored -> { })
                .report(UUID.randomUUID(), workspace, UUID.randomUUID(), "ACCEPTED"))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.status().value()).isEqualTo(503));
    }

    private void assertNotFound(AnswerOutcomes outcomes, UUID user, UUID answer) {
        assertThatThrownBy(() -> outcomes.report(user, workspace, answer, "ACCEPTED"))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.code()).isEqualTo("AI_ANSWER_NOT_FOUND"));
    }

    private AnswerOutcomes outcomes(boolean enabled, Consumer<UUID> fence) {
        return new AnswerOutcomes(data, new DataSourceTransactionManager(data), fence,
                mock(WorkspaceMembershipChecker.class), enabled, meters, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private UUID row(Instant shownAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO ai_answer_outcomes VALUES (?, ?, 'suggested_fix', 'model', 'SHOWN', ?, NULL)",
                id, workspace, Timestamp.from(shownAt));
        return id;
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM ai_answer_outcomes", Integer.class);
    }

    private double count(String outcome) {
        return meters.find("devflow.ai.answer_outcomes").tag("outcome", outcome).counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
    }
}
