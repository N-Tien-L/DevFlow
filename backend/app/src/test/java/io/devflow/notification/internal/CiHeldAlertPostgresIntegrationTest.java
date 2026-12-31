package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** D7 in the monolith: an alert waits for the analysis, and each recipient gets exactly one item. */
@SpringBootTest(properties = {
        "devflow.notification.email.enabled=false",
        "devflow.notification.ci-alert.delay=PT5M",
        "devflow.notification.ci-alert.sweep-delay=PT1H"})
class CiHeldAlertPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final Instant START = Instant.parse("2026-11-01T10:00:00Z");
    private static final Duration DELAY = Duration.ofMinutes(5);
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    static final Database DB = newPostgresDatabase();

    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEventPublisher events;
    @Autowired CiAlertHold hold;
    @Autowired MeterRegistry metrics;
    @Autowired PlatformTransactionManager transactions;
    @MockitoSpyBean NotificationEmailEligibility eligibility;
    @MockitoSpyBean ChatWebhookEventListeners chat;

    private UUID user;
    private UUID workspace;
    private UUID task;
    private UUID pipeline;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        Clock testClock() {
            return mutableClock(ZoneOffset.UTC);
        }

        private Clock mutableClock(ZoneId zone) {
            return new Clock() {
                @Override public ZoneId getZone() { return zone; }
                @Override public Clock withZone(ZoneId other) { return mutableClock(other); }
                @Override public Instant instant() { return NOW.get(); }
            };
        }
    }

    @BeforeEach
    void seed() {
        NOW.set(START);
        jdbc.update("DELETE FROM ci_held_alerts");
        jdbc.update("DELETE FROM ci_analysis_results");
        user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id,email,full_name,password_hash,status,email_verified_at)
                VALUES (?,?,'Held','fixture','ACTIVE',now())
                """, user, user + "@example.test");
        workspace = jdbc.queryForObject("INSERT INTO workspaces(name,slug,owner_id) VALUES ('Held',?,?) RETURNING id",
                UUID.class, "held-" + user, user);
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER')", workspace, user);
        jdbc.update("INSERT INTO notification_preferences(user_id) VALUES (?)", user);
        jdbc.update("""
                INSERT INTO notification_channels(user_id, category, in_app, email_mode)
                VALUES (?, 'CI_FAILURE', TRUE, 'IMMEDIATE')
                """, user);
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        task = jdbc.queryForObject(
                "INSERT INTO tasks(column_id,title,position,assignee_id) VALUES (?,'Held',0,?) RETURNING id",
                UUID.class, column, user);
        pipeline = UUID.randomUUID();
    }

    @Test
    void anAlertWaitsForTheResultAndIsSentOnce() {
        fail(pipeline);
        hold.sweep();
        assertThat(titles()).isEmpty();
        assertThat(emails()).isZero();
        verify(chat, never()).send(any());

        finish(pipeline, "READY", false);
        hold.sweep();
        NOW.set(START.plus(Duration.ofHours(1)));
        hold.sweep();

        assertThat(titles()).containsExactly("CI failure analyzed");
        assertThat(emails()).isOne();
        verify(chat).send(any());
        assertThat(held()).isZero();
    }

    @Test
    void aResultThatCameFirstSendsTheAlertAtOnce() {
        finish(pipeline, "TEAM_FIX", false);
        fail(pipeline);

        assertThat(titles()).containsExactly("CI failure: team fix available");
        assertThat(held()).isZero();
    }

    @Test
    void aRepeatedFailureTellsNobodyInEitherOrder() {
        fail(pipeline);
        finish(pipeline, "READY", true);
        UUID other = UUID.randomUUID();
        finish(other, "READY", true);
        fail(other);
        NOW.set(START.plus(DELAY));
        hold.sweep();

        assertThat(titles()).isEmpty();
        assertThat(emails()).isZero();
        assertThat(held()).isZero();
    }

    @Test
    void theAlertGoesOutWithoutAResultWhenItsTimeIsUpAndALaterResultSendsNoSecondOne() {
        fail(pipeline);
        NOW.set(START.plus(DELAY).minusSeconds(1));
        hold.sweep();
        assertThat(titles()).isEmpty();
        NOW.set(START.plus(DELAY));
        hold.sweep();
        finish(pipeline, "READY", false);
        hold.sweep();

        assertThat(titles()).containsExactly("CI failure");
        assertThat(emails()).isOne();
    }

    @Test
    void duplicatesAndTwoSweepsAtOnceSendOnce() {
        fail(pipeline);
        fail(pipeline);
        finish(pipeline, "READY", false);
        finish(pipeline, "READY", false);
        CompletableFuture.allOf(CompletableFuture.runAsync(hold::sweep), CompletableFuture.runAsync(hold::sweep))
                .join();
        fail(pipeline);
        hold.sweep();

        assertThat(titles()).hasSize(1);
        assertThat(emails()).isOne();
    }

    @Test
    void aSendThatFailsIsTriedAgainLaterAndNeverDoubled() {
        fail(pipeline);
        doThrow(new IllegalStateException("boom")).when(eligibility).currentTask(any(), any(), any());
        NOW.set(START.plus(DELAY));
        hold.sweep();
        assertThat(titles()).isEmpty();
        assertThat(held()).isOne();
        assertThat(metrics.counter("devflow.notification.held_alert", "result", "error").count()).isPositive();

        org.mockito.Mockito.reset(eligibility);
        hold.sweep();
        assertThat(titles()).as("waits before the next try").isEmpty();
        NOW.set(START.plus(DELAY).plusSeconds(5));
        hold.sweep();
        assertThat(titles()).hasSize(1);
        assertThat(held()).isZero();
    }

    @Test
    void aRemovedTaskGetsNoAlert() {
        fail(pipeline);
        jdbc.update("DELETE FROM tasks WHERE id = ?", task);
        NOW.set(START.plus(DELAY));
        hold.sweep();

        assertThat(titles()).isEmpty();
        assertThat(held()).isZero();
    }

    @Test
    void anErasedWorkspaceLosesItsRows() {
        fail(pipeline);
        finish(UUID.randomUUID(), "READY", false);

        new TransactionTemplate(transactions).executeWithoutResult(
                status -> events.publishEvent(new WorkspaceDeletedEvent(workspace, user)));

        assertThat(held()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ci_analysis_results WHERE workspace_id = ?",
                Integer.class, workspace)).isZero();
    }

    @Test
    void theSummaryBeforeAndAfterSendingAddsNoItem() {
        fail(pipeline);
        summarize();
        assertThat(titles()).isEmpty();
        NOW.set(START.plus(DELAY));
        hold.sweep();
        summarize();

        assertThat(titles()).containsExactly("CI failure");
        assertThat(emails()).isOne();
    }

    private void fail(UUID run) {
        events.publishEvent(new CiTaskFailedEvent(CiTaskFailedEvent.idFor(run, task), workspace, UUID.randomUUID(),
                run, task, UUID.randomUUID(), START));
    }

    private void finish(UUID run, String result, boolean repeated) {
        events.publishEvent(new CiAnalysisFinishedEvent(workspace, run, List.of(task), result, repeated, START));
    }

    private void summarize() {
        events.publishEvent(new CiFailureSummarizedEvent(pipeline.toString(), "private", task));
    }

    private List<String> titles() {
        return jdbc.queryForList("SELECT title FROM notifications WHERE recipient_id = ?", String.class, user);
    }

    private int emails() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification_email_outbox WHERE recipient_id = ?",
                Integer.class, user);
    }

    private int held() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ci_held_alerts WHERE workspace_id = ?", Integer.class,
                workspace);
    }
}
