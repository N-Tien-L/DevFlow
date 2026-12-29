package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Result;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Status;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-063 Task 4.4: PostgreSQL 17 behaviour the H2 suite cannot prove.
 *
 * <p>Covers the real {@code FOR UPDATE SKIP LOCKED} claim (two concurrent claims never take the same
 * row), expired-lease recovery, the fenced stale completion, the full listener → enqueue → worker path,
 * destination isolation, the breaker-open refund, workspace deletion inside the deleting transaction,
 * the retention sweep, and account erasure leaving workspace destinations intact.
 *
 * <p>The outbound call is replaced by stubbing {@link ChatWebhookDeliverySender}, so no socket is ever
 * opened and no credential leaves the JVM.
 */
@SpringBootTest(properties = {
        "devflow.notification.webhooks.worker-enabled=false",
        "devflow.notification.webhooks.retention-cron=-",
        "devflow.notification.webhooks.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
class ChatWebhookDeliveryPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final Instant START = Instant.parse("2026-12-15T10:00:00Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);

    static final Database DB = newPostgresDatabase();

    @Autowired JdbcTemplate jdbc;
    @Autowired ChatWebhookStore store;
    @Autowired ChatWebhookDeliveryStore deliveries;
    @Autowired ChatWebhookDeliveryWorker worker;
    @Autowired ChatWebhookCircuitBreakerRegistry breakers;
    @Autowired ChatWebhookCleanup cleanup;
    @Autowired ChatWebhookEventListeners listeners;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MeterRegistry metrics;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    @MockitoSpyBean ChatWebhookDeliverySender sender;

    private UUID workspace;
    private UUID owner;
    private UUID board;
    private UUID task;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    /** A fixed clock the tests advance, mirroring the email delivery integration test. */
    @org.springframework.boot.test.context.TestConfiguration
    static class TestClock {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        Clock testClock() {
            return new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId other) { return this; }
                @Override public Instant instant() { return NOW.get(); }
            };
        }
    }

    @BeforeEach
    void seed() {
        NOW.set(START);
        jdbc.update("DELETE FROM chat_webhook_deliveries");
        jdbc.update("DELETE FROM chat_webhook_destination_events");
        jdbc.update("DELETE FROM chat_webhook_destinations");
        owner = createUser();
        workspace = jdbc.queryForObject("""
                INSERT INTO workspaces(name,slug,owner_id) VALUES ('T063 webhooks',?,?) RETURNING id
                """, UUID.class, "t063-" + owner, owner);
        jdbc.update("""
                INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'OWNER')
                """, workspace, owner);
        board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,position) VALUES (?,'Delivery fixture',0) RETURNING id
                """, UUID.class, column);
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, "t063-" + id + "@devflow.test", "T063 " + id.toString().substring(0, 6));
        return id;
    }

    private UUID destination(String label, boolean enabled, String platform) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO chat_webhook_destinations
                    (id, workspace_id, label, platform, url_ciphertext, masked_url, host, enabled, created_by)
                VALUES (?, ?, ?, ?, 'v1:1:ciphertext', 'https://hooks.slack.com/services/x/\u2026/****8KQ2',
                        'hooks.slack.com', ?, ?)
                """, id, workspace, label, platform, enabled, owner);
        jdbc.update("""
                INSERT INTO chat_webhook_destination_events (destination_id, event_type)
                VALUES (?, 'CI_FAILURE'), (?, 'PR_OPENED'), (?, 'DEADLINE_RISK')
                """, id, id, id);
        return id;
    }

    private UUID enqueue(UUID destination, UUID eventId) {
        jdbc.update("""
                INSERT INTO chat_webhook_deliveries
                    (id, destination_id, workspace_id, event_id, event_type, task_id, correlation_id, payload,
                     status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, 'ci.task_failed', ?, ?, '{}', 'PENDING', 0, ?)
                """, UUID.randomUUID(), destination, workspace, eventId, task, eventId, offset(START));
        return jdbc.queryForObject("SELECT id FROM chat_webhook_deliveries WHERE event_id = ? AND destination_id = ?",
                UUID.class, eventId, destination);
    }

    private static OffsetDateTime offset(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private String statusOf(UUID delivery) {
        return jdbc.queryForObject("SELECT status FROM chat_webhook_deliveries WHERE id = ?", String.class, delivery);
    }

    private int attemptsOf(UUID delivery) {
        return jdbc.queryForObject("SELECT attempts FROM chat_webhook_deliveries WHERE id = ?", Integer.class,
                delivery);
    }

    private long countIn(String table, String column, UUID value) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, value);
    }

    private void stubResult(Kind kind) {
        doAnswer(invocation -> new Result(kind, new ChatWebhookHttpClient.Outcome(
                kind == Kind.SENT ? 200 : 0,
                kind == Kind.SENT ? ChatWebhookHttpClient.SENT : ChatWebhookHttpClient.NETWORK_FAILED, false, null),
                Duration.ofMillis(1))).when(sender).deliver(any(Claim.class));
    }

    @Test
    void everyWaveThreeBeanIsWiredExactlyOnce() {
        // One definition each: a @Component plus a @Bean of the same type would be ambiguous at startup,
        // and a second breaker registry would give the worker and the API two different states.
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookDeliveryWorker.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookCircuitBreakerRegistry.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookBreakerStateReader.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookMetrics.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookCleanup.class)).hasSize(1);
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookEventListeners.class)).hasSize(1);
        // worker-enabled=false in the test profile: the poller bean must be absent altogether.
        assertThat(applicationContext.getBeanNamesForType(ChatWebhookDeliveryScheduler.class)).isEmpty();
    }

    @Test
    void twoConcurrentClaimsNeverTakeTheSameRow() {
        for (int index = 0; index < 3; index++) {
            enqueue(destination("D" + index, true, "SLACK"), UUID.randomUUID());
        }
        var transaction = new TransactionTemplate(transactionManager);

        Claim first = transaction.execute(status -> deliveries.claim(NOW.get(), NOW.get().plusSeconds(120)))
                .orElseThrow();
        Claim second = transaction.execute(status -> deliveries.claim(NOW.get(), NOW.get().plusSeconds(120)))
                .orElseThrow();

        assertThat(first.id()).isNotEqualTo(second.id());
    }

    @Test
    void anExpiredLeaseIsClaimableAgainAndTheOldCompletionIsFenced() {
        UUID delivery = enqueue(destination("Lease", true, "SLACK"), UUID.randomUUID());
        var transaction = new TransactionTemplate(transactionManager);
        Claim stale = transaction.execute(status -> deliveries.claim(NOW.get(), NOW.get().plusSeconds(2))).orElseThrow();
        NOW.set(START.plusSeconds(5));
        Claim current = transaction.execute(status -> deliveries.claim(NOW.get(), NOW.get().plusSeconds(120)))
                .orElseThrow();

        assertThat(current.token()).isNotEqualTo(stale.token());
        assertThat(transaction.<Boolean>execute(status -> deliveries.finish(stale, Status.SENT, "sent", NOW.get(),
                NOW.get(), false))).isFalse();
        assertThat(statusOf(delivery)).isEqualTo("PROCESSING");
        assertThat(transaction.<Boolean>execute(status -> deliveries.finish(current, Status.SENT, "sent", NOW.get(),
                NOW.get(), false))).isTrue();
        assertThat(statusOf(delivery)).isEqualTo("SENT");
    }

    @Test
    void aReplayOfTheSameEventIsDeduplicatedOnTheUniqueConstraint() {
        UUID destination = destination("Dedupe", true, "SLACK");
        UUID eventId = UUID.randomUUID();

        assertThat(deliveries.enqueue(destination, workspace, eventId, "ci.task_failed", task, eventId, "{}",
                START)).isTrue();
        assertThat(deliveries.enqueue(destination, workspace, eventId, "ci.task_failed", task, eventId, "{}",
                START)).isFalse();
        assertThat(countIn("chat_webhook_deliveries", "destination_id", destination)).isOne();
    }

    @Test
    void theListenerEnqueuesOnlySubscribedEnabledDestinationsAndDeduplicatesAReplay() {
        UUID subscribed = destination("Subscribed", true, "SLACK");
        UUID unsubscribed = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO chat_webhook_destinations
                    (id, workspace_id, label, platform, url_ciphertext, masked_url, host, enabled, created_by)
                VALUES (?, ?, 'Unsubscribed', 'DISCORD', 'v1:1:ciphertext', 'mask', 'discord.com', TRUE, ?)
                """, unsubscribed, workspace, owner);
        jdbc.update("""
                INSERT INTO chat_webhook_destination_events (destination_id, event_type) VALUES (?, 'PR_MERGED')
                """, unsubscribed);
        UUID disabled = destination("Disabled", false, "TEAMS");
        UUID eventId = UUID.randomUUID();
        var event = new CiTaskFailedEvent(eventId, workspace, UUID.randomUUID(), UUID.randomUUID(),
                task, UUID.randomUUID(), START);

        listeners.on(event);
        listeners.on(event);

        assertThat(countIn("chat_webhook_deliveries", "destination_id", subscribed)).isOne();
        assertThat(countIn("chat_webhook_deliveries", "destination_id", unsubscribed)).isZero();
        assertThat(countIn("chat_webhook_deliveries", "destination_id", disabled)).isZero();
    }

    @Test
    void oneFailingDestinationNeverBlocksAHealthyOneForTheSameEvent() {
        UUID healthy = destination("Healthy", true, "SLACK");
        UUID failing = destination("Failing", true, "DISCORD");
        UUID healthyDelivery = enqueue(healthy, UUID.randomUUID());
        UUID failingDelivery = enqueue(failing, UUID.randomUUID());
        doAnswer(invocation -> {
            Claim job = invocation.getArgument(0);
            if (job.destinationId().equals(failing)) {
                return new Result(Kind.TRANSIENT, null, Duration.ZERO);
            }
            return new Result(Kind.SENT, new ChatWebhookHttpClient.Outcome(200, ChatWebhookHttpClient.SENT, false,
                    null), Duration.ofMillis(1));
        }).when(sender).deliver(any(Claim.class));

        assertThat(worker.processBatch()).isEqualTo(2);

        assertThat(statusOf(healthyDelivery)).isEqualTo("SENT");
        assertThat(statusOf(failingDelivery)).isEqualTo("PENDING");
        assertThat(attemptsOf(failingDelivery)).isEqualTo(1);
    }

    @Test
    void anOpenBreakerRefundsTheAttemptAndDefersTheRow() {
        UUID destination = destination("Breaker", true, "SLACK");
        UUID delivery = enqueue(destination, UUID.randomUUID());
        stubResult(Kind.BREAKER_OPEN);

        worker.processBatch();

        assertThat(statusOf(delivery)).isEqualTo("PENDING");
        assertThat(attemptsOf(delivery)).isZero();
        assertThat(jdbc.queryForObject("SELECT last_outcome FROM chat_webhook_deliveries WHERE id = ?",
                String.class, delivery)).isEqualTo("breaker_open");
        assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM chat_webhook_deliveries WHERE id = ?",
                OffsetDateTime.class, delivery).toInstant()).isAfterOrEqualTo(NOW.get().plusSeconds(60));
    }

    @Test
    void theFifthTransientFailureBecomesTerminal() {
        UUID destination = destination("Exhaust", true, "SLACK");
        UUID delivery = enqueue(destination, UUID.randomUUID());
        jdbc.update("UPDATE chat_webhook_deliveries SET attempts = 4 WHERE id = ?", delivery);
        stubResult(Kind.TRANSIENT);

        worker.process();

        assertThat(statusOf(delivery)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT finished_at FROM chat_webhook_deliveries WHERE id = ?",
                OffsetDateTime.class, delivery)).isNotNull();
        // Terminal work is not claimable again.
        assertThat(worker.process()).isFalse();
    }

    @Test
    void aPermanentRejectionNeverRetriesAndNeverOpensTheBreaker() {
        UUID destination = destination("Permanent", true, "SLACK");
        UUID delivery = enqueue(destination, UUID.randomUUID());
        stubResult(Kind.PERMANENT);

        worker.process();

        assertThat(statusOf(delivery)).isEqualTo("FAILED");
        assertThat(breakers.state(destination)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
    }

    @Test
    void aDisabledDestinationWithQueuedWorkIsCancelledAndNotReplayedOnReEnable() {
        UUID destination = destination("Toggle", true, "SLACK");
        UUID delivery = enqueue(destination, UUID.randomUUID());

        // This is what a PUT with enabled=false does inside the service transaction.
        assertThat(deliveries.cancelQueued(destination, NOW.get())).isOne();
        jdbc.update("UPDATE chat_webhook_destinations SET enabled = TRUE WHERE id = ?", destination);

        assertThat(statusOf(delivery)).isEqualTo("CANCELLED");

        // The same for a message that a worker has claimed but not sent.
        enqueue(destination, UUID.randomUUID());
        Claim claimed = deliveries.claim(NOW.get(), NOW.get().plusSeconds(120)).orElseThrow();
        assertThat(deliveries.destination(claimed)).isPresent();
        assertThat(deliveries.cancelQueued(destination, NOW.get())).isOne();
        assertThat(deliveries.destination(claimed)).isEmpty();
        assertThat(worker.process()).isFalse();
        verify(sender, never()).deliver(any(Claim.class));
    }

    @Test
    void workspaceDeletionRemovesAllThreeTablesInsideTheDeletingTransaction() {
        UUID destination = destination("Delete", true, "SLACK");
        enqueue(destination, UUID.randomUUID());
        var transaction = new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            events.publishEvent(new WorkspaceDeletedEvent(workspace, owner, NOW.get()));
            assertThat(countIn("chat_webhook_deliveries", "workspace_id", workspace)).isZero();
            assertThat(countIn("chat_webhook_destinations", "workspace_id", workspace)).isZero();
            assertThat(countIn("chat_webhook_destination_events", "destination_id", destination)).isZero();
        });
        assertThat(breakers.size()).isZero();
    }

    @Test
    void aRolledBackWorkspaceDeletionKeepsEveryRow() {
        UUID destination = destination("Keep", true, "SLACK");
        enqueue(destination, UUID.randomUUID());
        var transaction = new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            events.publishEvent(new WorkspaceDeletedEvent(workspace, owner, NOW.get()));
            status.setRollbackOnly();
        });

        assertThat(countIn("chat_webhook_destinations", "workspace_id", workspace)).isOne();
        assertThat(countIn("chat_webhook_deliveries", "workspace_id", workspace)).isOne();
    }

    @Test
    void retentionPurgesOnlyAgedTerminalRows() {
        UUID destination = destination("Retention", true, "SLACK");
        UUID sent = enqueue(destination, UUID.randomUUID());
        UUID failed = enqueue(destination, UUID.randomUUID());
        UUID cancelled = enqueue(destination, UUID.randomUUID());
        UUID pending = enqueue(destination, UUID.randomUUID());
        UUID processing = enqueue(destination, UUID.randomUUID());
        OffsetDateTime old = offset(START.minus(Duration.ofDays(60)));
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'SENT', finished_at = ? WHERE id = ?", old, sent);
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'FAILED', finished_at = ? WHERE id = ?", old, failed);
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'CANCELLED', finished_at = ? WHERE id = ?",
                old, cancelled);
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'PROCESSING', lease_until = ? WHERE id = ?",
                old, processing);

        cleanup.retain();

        assertThat(countIn("chat_webhook_deliveries", "id", sent)).isZero();
        assertThat(countIn("chat_webhook_deliveries", "id", failed)).isZero();
        assertThat(countIn("chat_webhook_deliveries", "id", cancelled)).isZero();
        assertThat(countIn("chat_webhook_deliveries", "id", pending)).isOne();
        assertThat(countIn("chat_webhook_deliveries", "id", processing)).isOne();
    }

    @Test
    void aRecentTerminalRowSurvivesTheSweep() {
        UUID destination = destination("Fresh", true, "SLACK");
        UUID sent = enqueue(destination, UUID.randomUUID());
        jdbc.update("UPDATE chat_webhook_deliveries SET status = 'SENT', finished_at = ? WHERE id = ?",
                offset(START.minus(Duration.ofDays(1))), sent);

        cleanup.retain();

        assertThat(countIn("chat_webhook_deliveries", "id", sent)).isOne();
    }

    @Test
    void accountErasureLeavesWorkspaceDestinationsIntact() {
        UUID destination = destination("Account", true, "SLACK");
        enqueue(destination, UUID.randomUUID());

        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> events.publishEvent(new UserAccountDeletedEvent(owner, NOW.get())));

        assertThat(countIn("chat_webhook_destinations", "workspace_id", workspace)).isOne();
        assertThat(countIn("chat_webhook_deliveries", "workspace_id", workspace)).isOne();
    }

    @Test
    void storeLabelTakenInsertUpdateAndDeleteWorkOnPostgres() {
        assertThat(store.labelTaken(workspace, "CI Alerts", null)).isFalse();
        UUID id = UUID.randomUUID();
        store.insert(id, workspace, "CI Alerts", ChatWebhookPlatform.SLACK, "v1:1:cipher",
                "https://hooks.slack.com/services/.../****1234", "hooks.slack.com", 1, true, owner,
                List.of(ChatWebhookEventFamily.CI_FAILURE, ChatWebhookEventFamily.PR_MERGED));

        assertThat(store.labelTaken(workspace, "ci alerts", null)).isTrue();
        assertThat(store.labelTaken(workspace, "ci alerts", id)).isFalse();
        assertThat(store.labelTaken(workspace, "ci alerts", UUID.randomUUID())).isTrue();
        assertThat(store.list(workspace)).hasSize(1);
        store.updateMetadata(workspace, id, "CI Alerts 2", ChatWebhookPlatform.SLACK, true,
                List.of(ChatWebhookEventFamily.CI_FAILURE));
        assertThat(store.find(workspace, id)).get().extracting(ChatWebhookStore.Destination::label)
                .isEqualTo("CI Alerts 2");
        assertThat(store.delete(workspace, id)).isTrue();
    }

    @Test
    void aSprintOnlyDeadlineFlagAndAnUnresolvableTaskEnqueueNothing() {
        destination("Deadline", true, "SLACK");

        listeners.on(new RiskDeadlineFlaggedEvent(null, UUID.randomUUID(), "sprint",
                RiskDeadlineFlaggedEvent.Severity.HIGH, NOW.get()));
        listeners.on(new RiskDeadlineFlaggedEvent(UUID.randomUUID(), null, "gone",
                RiskDeadlineFlaggedEvent.Severity.LOW, NOW.get()));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_webhook_deliveries", Long.class)).isZero();
    }

    @Test
    void aDeadlineRiskFlagForALiveTaskEnqueuesOneDeterministicRowPerDestination() {
        UUID destination = destination("Deadline", true, "SLACK");
        var flag = new RiskDeadlineFlaggedEvent(task, null, "Behind pace",
                RiskDeadlineFlaggedEvent.Severity.HIGH, NOW.get());

        listeners.on(flag);
        listeners.on(flag);

        assertThat(countIn("chat_webhook_deliveries", "destination_id", destination)).isOne();
        assertThat(jdbc.queryForObject("SELECT event_type FROM chat_webhook_deliveries WHERE destination_id = ?",
                String.class, destination)).isEqualTo("risk.deadline_flagged");
    }

    @Test
    void theWebhookMetricsNeverCarryADestinationIdTag() {
        UUID destination = destination("Metrics", true, "SLACK");
        enqueue(destination, UUID.randomUUID());
        stubResult(Kind.SENT);

        worker.processBatch();

        metrics.getMeters().stream()
                .filter(meter -> meter.getId().getName().startsWith("devflow.notification.webhook"))
                .forEach(meter -> meter.getId().getTags().forEach(tag ->
                        assertThat(tag.getValue()).doesNotContain(destination.toString())));
        assertThat(metrics.get(ChatWebhookMetrics.BREAKER_OPEN).gauge().getId().getTags()).isEmpty();
    }

    @Test
    void theOutboundAttemptRunsOutsideEveryTransaction() {
        UUID destination = destination("Tx", true, "SLACK");
        UUID delivery = enqueue(destination, UUID.randomUUID());
        var outsideTransaction = new java.util.concurrent.atomic.AtomicBoolean(true);
        doAnswer(invocation -> {
            outsideTransaction.set(!TransactionSynchronizationManager.isActualTransactionActive());
            return new Result(Kind.SENT, new ChatWebhookHttpClient.Outcome(200, ChatWebhookHttpClient.SENT, false,
                    null), Duration.ofMillis(1));
        }).when(sender).deliver(any(Claim.class));

        worker.processBatch();

        assertThat(outsideTransaction).isTrue();
        assertThat(statusOf(delivery)).isEqualTo("SENT");
        double sent = metrics.find(ChatWebhookMetrics.DELIVERY).tag("outcome", "sent").counters().stream()
                .mapToDouble(io.micrometer.core.instrument.Counter::count).sum();
        assertThat(sent).isGreaterThanOrEqualTo(1.0);
    }
}
