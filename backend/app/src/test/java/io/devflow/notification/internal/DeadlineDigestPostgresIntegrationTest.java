package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The daily collection of deadline alerts in the monolith. The split runner has DeadlineDigestIntegrationTest. */
@SpringBootTest(properties = {
        "devflow.notification.email.enabled=false",
        "devflow.notification.deadline-digest.enabled=true",
        "devflow.notification.deadline-digest.time-zone=Asia/Ho_Chi_Minh",
        "devflow.notification.deadline-digest.sweep-delay=PT1H"})
class DeadlineDigestPostgresIntegrationTest extends SharedPostgresDatabase {
    /** 17:00 in Vietnam, so the digest without a preference is due at 02:00 UTC. */
    private static final Instant START = Instant.parse("2026-11-01T10:00:00Z");
    private static final Instant MORNING = Instant.parse("2026-11-02T02:00:00Z");
    private static final Instant DUE = Instant.parse("2026-11-04T09:30:00.123456Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    static final Database DB = newPostgresDatabase();

    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEventPublisher events;
    @Autowired DeadlineDigestJob job;
    @Autowired NotificationRepository inbox;
    @Autowired PlatformTransactionManager transactions;

    private UUID user;
    private UUID workspace;
    private UUID column;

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
        jdbc.update("DELETE FROM deadline_risk_pending");
        user = user();
        workspace = workspace(user);
        column = column(workspace);
    }

    @Test
    void threeTasksBecomeOneAlertAtTheDigestTime() {
        UUID first = task(column, "Write it");
        UUID second = task(column, "Test it");
        UUID third = task(column, "Ship it");
        List.of(first, second, third).forEach(task -> flag(task, Severity.MEDIUM));
        // The same alert again changes nothing.
        flag(first, Severity.LOW);
        job.sweep();
        NOW.set(MORNING.minusSeconds(1));
        job.sweep();
        assertThat(inbox()).isEmpty();

        NOW.set(MORNING);
        job.sweep();
        job.sweep();

        assertThat(inbox()).singleElement().satisfies(alert -> {
            assertThat(alert.type()).isEqualTo("risk.deadline_digest");
            assertThat(alert.workspaceId()).isEqualTo(workspace);
            assertThat(alert.referenceId()).isNull();
            assertThat(alert.title()).isEqualTo("Deadlines at risk");
            assertThat(alert.content()).startsWith("3 of your tasks have a deadline risk: T-0").doesNotContain("it");
            assertThat(alert.details().total()).isEqualTo(3);
            assertThat(alert.details().tasks()).extracting(task -> task.id(), task -> task.title())
                    .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(first, "Write it"),
                            org.assertj.core.groups.Tuple.tuple(second, "Test it"),
                            org.assertj.core.groups.Tuple.tuple(third, "Ship it"));
            // 55.5 hours are left at the digest, not the 20 of the scan.
            assertThat(alert.details().tasks()).allMatch(task -> task.reasons()
                    .equals(List.of(new Reason(ReasonCode.NOT_FINISHED, 55))));
        });
        assertThat(pending()).isZero();
    }

    @Test
    void aHighAlertIsSentAtOnceAndTakesItsTaskOutOfTheDigest() {
        UUID task = task(column, "Worse");
        flag(task, Severity.MEDIUM);
        flag(task, Severity.HIGH);

        assertThat(inbox()).singleElement().satisfies(alert -> {
            assertThat(alert.type()).isEqualTo("risk.deadline_flagged");
            assertThat(alert.referenceId()).isEqualTo(task);
        });
        NOW.set(MORNING);
        job.sweep();
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void waitingAlertsGoWithTheTaskTheWorkspaceAndTheUser() {
        UUID task = task(column, "Removed");
        flag(task, Severity.LOW);
        inTransaction(() -> events.publishEvent(new TaskReferencesRemovedEvent(Set.of(task))));
        assertThat(pending()).isZero();

        flag(task(column, "Erased"), Severity.LOW);
        inTransaction(() -> events.publishEvent(new WorkspaceDeletedEvent(workspace, user)));
        assertThat(pending()).isZero();

        UUID owner = user();
        UUID foreign = workspace(owner);
        join(foreign, user);
        flag(task(column(foreign), "Orphaned"), Severity.LOW);
        assertThat(pending()).isOne();
        jdbc.update("DELETE FROM workspaces WHERE id = ?", workspace);
        jdbc.update("DELETE FROM users WHERE id = ?", user);
        assertThat(pending()).isZero();
    }

    @Test
    void anAlertAboutTwoWorkspacesGoesWithEither() {
        UUID other = workspace(user);
        flag(task(column, "Here"), Severity.LOW);
        flag(task(column(other), "There"), Severity.LOW);
        NOW.set(MORNING);
        job.sweep();
        assertThat(inbox()).singleElement().satisfies(alert -> assertThat(alert.workspaceId()).isNull());

        inTransaction(() -> events.publishEvent(new WorkspaceDeletedEvent(other, user)));
        assertThat(inbox()).isEmpty();
    }

    @Test
    void twoWorkersSendOneAlert() {
        for (int day = 0; day < 5; day++) {
            NOW.set(START.plus(Duration.ofDays(day)));
            flag(task(column, "Twice"), Severity.MEDIUM);
            NOW.set(MORNING.plus(Duration.ofDays(day)));
            CompletableFuture.allOf(CompletableFuture.runAsync(job::sweep), CompletableFuture.runAsync(job::sweep)).join();
            assertThat(inbox()).hasSize(day + 1);
        }
    }

    private void flag(UUID task, Severity severity) {
        events.publishEvent(new RiskDeadlineFlaggedEvent(task, null, "Due in 20 hours and not finished", severity,
                NOW.get(), List.of(new Reason(ReasonCode.NOT_FINISHED, 20))));
        NOW.updateAndGet(now -> now.plusMillis(1));
    }

    private void inTransaction(Runnable work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> work.run());
    }

    private List<NotificationResponse> inbox() {
        return inbox.list(user, 0, 50);
    }

    private int pending() {
        return jdbc.queryForObject("SELECT count(*) FROM deadline_risk_pending", Integer.class);
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id,email,full_name,password_hash,status,email_verified_at)
                VALUES (?,?,'Digest','fixture','ACTIVE',now())
                """, id, id + "@example.test");
        return id;
    }

    private UUID workspace(UUID owner) {
        UUID id = jdbc.queryForObject("INSERT INTO workspaces(name,slug,owner_id) VALUES ('Digest',?,?) RETURNING id",
                UUID.class, "digest-" + UUID.randomUUID(), owner);
        join(id, owner);
        return id;
    }

    private void join(UUID joined, UUID member) {
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER')", joined, member);
    }

    private UUID column(UUID owner) {
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id",
                UUID.class, owner);
        return jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
    }

    private UUID task(UUID in, String title) {
        int position = jdbc.queryForObject("SELECT count(*) FROM tasks WHERE column_id = ?", Integer.class, in);
        return jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,position,assignee_id,due_date) VALUES (?,?,?,?,?) RETURNING id
                """, UUID.class, in, title, position, user, Timestamp.from(DUE));
    }
}
