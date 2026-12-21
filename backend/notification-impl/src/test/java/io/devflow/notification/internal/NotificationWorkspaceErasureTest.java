package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-064 Task 6.1/6.2: unified Notification workspace erasure over the full Notification workspace
 * inventory (inbox notifications, mutes, email outbox, chat webhook destinations/events/deliveries),
 * preserving global user preferences and unrelated workspaces, acknowledging {@code NOTIFICATION} once
 * only after every delete succeeds.
 */
class NotificationWorkspaceErasureTest {
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private final UUID workspaceA = UUID.fromString("e0640000-0000-4000-8000-000000000001");
    private final UUID workspaceB = UUID.fromString("e0640000-0000-4000-8000-000000000002");
    private final UUID userA = UUID.fromString("e0640000-0000-4000-8000-000000000011");
    private final UUID userB = UUID.fromString("e0640000-0000-4000-8000-000000000012");
    private final UUID destinationA = UUID.fromString("e0640000-0000-4000-8000-000000000021");
    private final UUID destinationB = UUID.fromString("e0640000-0000-4000-8000-000000000022");
    private final UUID boardA = UUID.fromString("e0640000-0000-4000-8000-000000000031");
    private final UUID boardB = UUID.fromString("e0640000-0000-4000-8000-000000000032");
    private final UUID taskA = UUID.fromString("e0640000-0000-4000-8000-000000000041");
    private final UUID taskB = UUID.fromString("e0640000-0000-4000-8000-000000000042");
    private final UUID eventA = UUID.fromString("e0640000-0000-4000-8000-000000000051");
    private final UUID eventB = UUID.fromString("e0640000-0000-4000-8000-000000000052");
    private final UUID outboxA = UUID.fromString("e0640000-0000-4000-8000-000000000061");
    private final UUID outboxB = UUID.fromString("e0640000-0000-4000-8000-000000000062");
    private final UUID deliveryA = UUID.fromString("e0640000-0000-4000-8000-000000000071");
    private final UUID deliveryB = UUID.fromString("e0640000-0000-4000-8000-000000000072");
    private final UUID correlationA = UUID.fromString("e0640000-0000-4000-8000-000000000081");

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private NotificationRepository repository;
    private NotificationEmailCleanup emailCleanup;
    private ChatWebhookCleanup webhookCleanup;
    private ChatWebhookCircuitBreakerRegistry breakers;
    private NotificationWorkspaceErasure erasure;

    @BeforeEach
    void setUp() throws Exception {
        var source = new DriverManagerDataSource(
                "jdbc:h2:mem:erasure-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(source);
        createSchema();
        transactions = new DataSourceTransactionManager(source);
        repository = new NotificationRepository(jdbc);
        var auth = mock(AuthApi.class);
        var board = mock(BoardApi.class);
        emailCleanup = new NotificationEmailCleanup(jdbc, auth, board, Clock.fixed(NOW, ZoneOffset.UTC),
                new NotificationProperties());
        breakers = new ChatWebhookCircuitBreakerRegistry(new SimpleMeterRegistry());
        webhookCleanup = new ChatWebhookCleanup(new ChatWebhookDeliveryStore(jdbc), breakers,
                new NotificationWebhookProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
        erasure = new NotificationWorkspaceErasure(repository, emailCleanup, webhookCleanup);
        seed();
    }

    private void createSchema() throws Exception {
        jdbc.execute("CREATE TABLE users (id UUID PRIMARY KEY)");
        try (var stream = getClass().getResourceAsStream("/db/migration/V11__notification_schema.sql")) {
            String schema = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?m)^--.*$", "")
                    .replace("gen_random_uuid()", "random_uuid()").replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE");
            for (String statement : schema.split(";")) {
                if (!statement.isBlank()) {
                    jdbc.execute(statement);
                }
            }
        }
        jdbc.execute("""
                CREATE TABLE notification_preferences (
                    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                    version BIGINT NOT NULL DEFAULT 0,
                    zone_id VARCHAR(100) NOT NULL DEFAULT 'UTC',
                    digest_time TIME NOT NULL DEFAULT '08:00',
                    digest_cutoff_at TIMESTAMP WITH TIME ZONE,
                    next_due_at TIMESTAMP WITH TIME ZONE,
                    digest_retry_after TIMESTAMP WITH TIME ZONE
                )""");
        jdbc.execute("""
                CREATE TABLE notification_channels (
                    user_id UUID NOT NULL REFERENCES notification_preferences(user_id) ON DELETE CASCADE,
                    category TEXT NOT NULL,
                    in_app BOOLEAN NOT NULL DEFAULT TRUE,
                    email_mode TEXT NOT NULL DEFAULT 'OFF',
                    PRIMARY KEY (user_id, category)
                )""");
        jdbc.execute("""
                CREATE TABLE notification_mutes (
                    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    workspace_id UUID NOT NULL,
                    scope TEXT NOT NULL CHECK (scope IN ('WORKSPACE', 'BOARD', 'TASK')),
                    target_id UUID NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (user_id, workspace_id, scope, target_id)
                )""");
        jdbc.execute("""
                CREATE TABLE notification_receipts (
                    event_id UUID NOT NULL,
                    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (event_id, recipient_id)
                )""");
        jdbc.execute("""
                CREATE TABLE notification_digest_runs (
                    id UUID PRIMARY KEY,
                    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    local_date DATE NOT NULL,
                    zone_id VARCHAR(100) NOT NULL,
                    cutoff_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    correlation_id UUID NOT NULL,
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    claim_token UUID,
                    lease_until TIMESTAMP WITH TIME ZONE,
                    UNIQUE (recipient_id, local_date),
                    UNIQUE (id, recipient_id)
                )""");
        jdbc.execute("""
                CREATE TABLE notification_email_outbox (
                    id UUID PRIMARY KEY,
                    event_id UUID NOT NULL,
                    recipient_id UUID NOT NULL,
                    workspace_id UUID NOT NULL,
                    board_id UUID NOT NULL,
                    task_id UUID NOT NULL,
                    category TEXT NOT NULL,
                    mode TEXT NOT NULL,
                    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    digest_run_id UUID,
                    correlation_id UUID NOT NULL,
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    claim_token UUID,
                    lease_until TIMESTAMP WITH TIME ZONE,
                    UNIQUE (event_id, recipient_id),
                    FOREIGN KEY (event_id, recipient_id) REFERENCES notification_receipts(event_id, recipient_id)
                        ON DELETE CASCADE,
                    FOREIGN KEY (digest_run_id, recipient_id) REFERENCES notification_digest_runs(id, recipient_id)
                        ON DELETE CASCADE
                )""");
        jdbc.execute("""
                CREATE TABLE chat_webhook_destinations (
                    id UUID PRIMARY KEY,
                    workspace_id UUID NOT NULL,
                    label VARCHAR(80) NOT NULL,
                    platform TEXT NOT NULL,
                    url_ciphertext TEXT NOT NULL,
                    masked_url VARCHAR(255) NOT NULL,
                    host VARCHAR(253) NOT NULL,
                    url_key_version INTEGER NOT NULL DEFAULT 1,
                    enabled BOOLEAN NOT NULL DEFAULT TRUE,
                    created_by UUID NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    version BIGINT NOT NULL DEFAULT 0
                )""");
        jdbc.execute("""
                CREATE TABLE chat_webhook_destination_events (
                    destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE,
                    event_type TEXT NOT NULL,
                    PRIMARY KEY (destination_id, event_type)
                )""");
        jdbc.execute("""
                CREATE TABLE chat_webhook_deliveries (
                    id UUID PRIMARY KEY,
                    destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE,
                    workspace_id UUID NOT NULL,
                    event_id UUID NOT NULL,
                    event_type TEXT NOT NULL,
                    task_id UUID,
                    correlation_id UUID NOT NULL,
                    payload TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    claim_token UUID,
                    lease_until TIMESTAMP WITH TIME ZONE,
                    last_outcome TEXT,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    finished_at TIMESTAMP WITH TIME ZONE,
                    UNIQUE (destination_id, event_id)
                )""");
    }

    private void seed() {
        jdbc.update("INSERT INTO users (id) VALUES (?), (?)", userA, userB);
        // Global user preferences and channels must survive workspace erasure.
        jdbc.update("""
                INSERT INTO notification_preferences (user_id, version, zone_id, digest_time)
                VALUES (?, 3, 'Asia/Ho_Chi_Minh', '09:30')
                """, userA);
        jdbc.update("""
                INSERT INTO notification_channels (user_id, category, in_app, email_mode)
                VALUES (?, 'ASSIGNMENT', TRUE, 'IMMEDIATE')
                """, userA);

        // Inbox notifications for workspace A, workspace B, and a global (null workspace) row.
        insertNotification(UUID.randomUUID(), UUID.randomUUID(), userA, workspaceA);
        insertNotification(UUID.randomUUID(), UUID.randomUUID(), userB, workspaceA);
        insertNotification(UUID.randomUUID(), UUID.randomUUID(), userA, workspaceB);
        insertNotification(UUID.randomUUID(), UUID.randomUUID(), userA, null);

        // Workspace mutes (WORKSPACE, BOARD, and TASK scopes).
        jdbc.update("""
                INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id, created_at)
                VALUES (?, ?, 'WORKSPACE', ?, CURRENT_TIMESTAMP),
                       (?, ?, 'BOARD', ?, CURRENT_TIMESTAMP),
                       (?, ?, 'TASK', ?, CURRENT_TIMESTAMP)
                """, userA, workspaceA, workspaceA, userA, workspaceA, boardA, userB, workspaceB, taskB);

        // Email outbox rows plus their receipts.
        jdbc.update("""
                INSERT INTO notification_receipts (event_id, recipient_id, received_at)
                VALUES (?, ?, CURRENT_TIMESTAMP), (?, ?, CURRENT_TIMESTAMP)
                """, eventA, userA, eventB, userB);
        jdbc.update("""
                INSERT INTO notification_email_outbox (id, event_id, recipient_id, workspace_id, board_id, task_id,
                    category, mode, occurred_at, received_at, correlation_id, status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ASSIGNMENT', 'IMMEDIATE', ?, ?, ?, 'PENDING', 0, ?)
                """, outboxA, eventA, userA, workspaceA, boardA, taskA, NOW, NOW, correlationA, NOW);
        jdbc.update("""
                INSERT INTO notification_email_outbox (id, event_id, recipient_id, workspace_id, board_id, task_id,
                    category, mode, occurred_at, received_at, correlation_id, status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ASSIGNMENT', 'IMMEDIATE', ?, ?, ?, 'PENDING', 0, ?)
                """, outboxB, eventB, userB, workspaceB, boardB, taskB, NOW, NOW, correlationA, NOW);

        // Chat webhook destinations, destination events, and deliveries.
        insertDestination(destinationA, workspaceA, "A alerts");
        insertDestination(destinationB, workspaceB, "B alerts");
        jdbc.update("""
                INSERT INTO chat_webhook_destination_events (destination_id, event_type)
                VALUES (?, 'CI_FAILURE'), (?, 'PR_OPENED')
                """, destinationA, destinationB);
        insertDelivery(deliveryA, destinationA, workspaceA, eventA);
        insertDelivery(deliveryB, destinationB, workspaceB, eventB);
    }

    private void insertNotification(UUID id, UUID eventId, UUID recipient, UUID workspaceId) {
        jdbc.update("""
                INSERT INTO notifications (id, event_id, recipient_id, workspace_id, type, title, content, created_at)
                VALUES (?, ?, ?, ?, 'task.assigned', 'Title', 'Content', ?)
                """, id, eventId, recipient, workspaceId, NOW);
    }

    private void insertDestination(UUID id, UUID workspaceId, String label) {
        jdbc.update("""
                INSERT INTO chat_webhook_destinations (id, workspace_id, label, platform, url_ciphertext, masked_url,
                    host, url_key_version, enabled, created_by)
                VALUES (?, ?, ?, 'SLACK', 'v1:1:fixture', 'https://hooks.slack.com/...', 'hooks.slack.com', 1, TRUE, ?)
                """, id, workspaceId, label, userA);
    }

    private void insertDelivery(UUID id, UUID destinationId, UUID workspaceId, UUID eventId) {
        jdbc.update("""
                INSERT INTO chat_webhook_deliveries (id, destination_id, workspace_id, event_id, event_type, task_id,
                    correlation_id, payload, status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, 'ci.task_failed', ?, ?, '{}', 'PENDING', 0, ?)
                """, id, destinationId, workspaceId, eventId, taskA, correlationA, NOW);
    }

    private long count(String table, String column, Object value) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, value);
    }

    @Test
    void erasesFullWorkspaceInventoryPreservesGlobalPreferencesAndOtherWorkspacesAndAcknowledgesOnce() {
        // Open a breaker for workspace A's destination so eviction is observable.
        for (int i = 0; i < 3; i++) {
            breakers.record(destinationA, new ChatWebhookHttpClient.Outcome(503,
                    ChatWebhookHttpClient.UPSTREAM_FAILED, false, null));
        }
        for (int i = 0; i < 3; i++) {
            breakers.record(destinationB, new ChatWebhookHttpClient.Outcome(503,
                    ChatWebhookHttpClient.UPSTREAM_FAILED, false, null));
        }
        assertThat(breakers.state(destinationA)).isEqualTo("OPEN");

        var event = new WorkspaceErasureRequestedEvent(workspaceA, NOW);
        new TransactionTemplate(transactions).executeWithoutResult(status -> erasure.eraseWorkspace(event));

        // Full workspace A inventory gone.
        assertThat(count("notifications", "workspace_id", workspaceA)).isZero();
        assertThat(count("notification_mutes", "workspace_id", workspaceA)).isZero();
        assertThat(count("notification_email_outbox", "workspace_id", workspaceA)).isZero();
        assertThat(count("chat_webhook_deliveries", "workspace_id", workspaceA)).isZero();
        assertThat(count("chat_webhook_destinations", "workspace_id", workspaceA)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM chat_webhook_destination_events WHERE destination_id = ?",
                Long.class, destinationA)).isZero();

        // Global preference rows, null-workspace notifications, and workspace B remain untouched.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_preferences WHERE user_id = ? AND version = 3",
                Long.class, userA)).isOne();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_channels WHERE user_id = ? AND category = 'ASSIGNMENT'",
                Long.class, userA)).isOne();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE workspace_id IS NULL", Long.class)).isOne();
        assertThat(count("notifications", "workspace_id", workspaceB)).isOne();
        assertThat(count("notification_mutes", "workspace_id", workspaceB)).isOne();
        assertThat(count("notification_email_outbox", "workspace_id", workspaceB)).isOne();
        assertThat(count("chat_webhook_deliveries", "workspace_id", workspaceB)).isOne();
        assertThat(count("chat_webhook_destinations", "workspace_id", workspaceB)).isOne();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM chat_webhook_destination_events WHERE destination_id = ?",
                Long.class, destinationB)).isOne();

        // Workspace A's breaker is evicted; workspace B's cached state survives.
        assertThat(breakers.state(destinationA)).isEqualTo(ChatWebhookBreakerStateReader.CLOSED);
        assertThat(breakers.state(destinationB)).isEqualTo("OPEN");

        // Exactly one NOTIFICATION acknowledgement; other participants remain unacknowledged.
        assertThat(event.acknowledgedParticipants()).containsExactly(Participant.NOTIFICATION);
        assertThat(event.duplicatedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).containsExactlyInAnyOrder(
                Participant.BOARD, Participant.GITCI, Participant.AI);
    }

    @Test
    void failureDuringNotificationDeletePropagatesWithoutAcknowledging() {
        var failingRepository = mock(NotificationRepository.class);
        when(failingRepository.deleteByWorkspaceId(workspaceA)).thenThrow(new IllegalStateException("boom"));
        var failingErasure = new NotificationWorkspaceErasure(failingRepository, emailCleanup, webhookCleanup);
        var event = new WorkspaceErasureRequestedEvent(workspaceA, NOW);

        assertThatThrownBy(() -> failingErasure.eraseWorkspace(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
        assertThat(event.acknowledgedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).contains(Participant.NOTIFICATION);
    }

    @Test
    void failureDuringEmailOrWebhookDeletePropagatesWithoutAcknowledging() {
        var failingEmail = mock(NotificationEmailCleanup.class);
        var emailErasure = new NotificationWorkspaceErasure(repository, failingEmail, webhookCleanup);
        var emailEvent = new WorkspaceErasureRequestedEvent(workspaceA, NOW);
        org.mockito.Mockito.doThrow(new IllegalStateException("email failure"))
                .when(failingEmail).removeWorkspaceRows(workspaceA);

        assertThatThrownBy(() -> emailErasure.eraseWorkspace(emailEvent))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("email failure");
        assertThat(emailEvent.acknowledgedParticipants()).isEmpty();

        var failingWebhook = mock(ChatWebhookCleanup.class);
        var webhookErasure = new NotificationWorkspaceErasure(repository, emailCleanup, failingWebhook);
        var webhookEvent = new WorkspaceErasureRequestedEvent(workspaceA, NOW);
        org.mockito.Mockito.doThrow(new IllegalStateException("webhook failure"))
                .when(failingWebhook).removeWorkspaceRows(workspaceA);

        assertThatThrownBy(() -> webhookErasure.eraseWorkspace(webhookEvent))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("webhook failure");
        assertThat(webhookEvent.acknowledgedParticipants()).isEmpty();
    }

    @Test
    void erasureListenerIsMandatoryTransactionalEventListener() throws Exception {
        var method = NotificationWorkspaceErasure.class
                .getMethod("eraseWorkspace", WorkspaceErasureRequestedEvent.class);
        assertThat(method.getAnnotation(EventListener.class)).isNotNull();
        var transactional = method.getAnnotation(Transactional.class);
        assertThat(transactional).isNotNull();
        assertThat(transactional.propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void existingWorkspaceDeletedHandlersStillDeleteWorkspaceRows() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            emailCleanup.removeWorkspace(new WorkspaceDeletedEvent(workspaceA, userA, NOW));
            webhookCleanup.removeWorkspace(new WorkspaceDeletedEvent(workspaceA, userA, NOW));
        });

        assertThat(count("notification_mutes", "workspace_id", workspaceA)).isZero();
        assertThat(count("notification_email_outbox", "workspace_id", workspaceA)).isZero();
        assertThat(count("chat_webhook_deliveries", "workspace_id", workspaceA)).isZero();
        assertThat(count("chat_webhook_destinations", "workspace_id", workspaceA)).isZero();
        assertThat(count("notifications", "workspace_id", workspaceA)).isEqualTo(2);
    }
}
