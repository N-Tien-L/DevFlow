package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.TaskCommentedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.internal.NotificationEmailStore.Queue;
import io.devflow.notification.internal.NotificationEmailStore.Status;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.internet.MimeMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"devflow.notification.email.enabled=false",
        "devflow.notification.ci-alert.delay=PT5M", "devflow.notification.ci-alert.sweep-delay=PT1H"})
@AutoConfigureMockMvc
class NotificationDeliveryPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final String API = "/api/v1/notifications";
    private static final Instant START = Instant.parse("2026-11-01T10:00:00Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    static final Database DB = newPostgresDatabase();

    @Autowired JdbcTemplate jdbc;
    @Autowired io.devflow.auth.api.AuthApi auth;
    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider tokens;
    @Autowired ApplicationEventPublisher events;
    @Autowired NotificationEmailWorker worker;
    @Autowired NotificationEmailSender sender;
    @Autowired NotificationDigests digests;
    @Autowired NotificationEmailStore outbox;
    @Autowired NotificationEmailCleanup cleanup;
    @Autowired NotificationPreferenceStore preferenceStore;
    @Autowired NotificationSettingsService settings;
    @Autowired Clock clock;
    @Autowired MeterRegistry metrics;
    @Autowired PlatformTransactionManager transactions;
    @Autowired CiAlertHold ciAlerts;
    @MockitoBean JavaMailSender transport;
    @MockitoBean NotificationSmtpTransport smtp;
    @MockitoSpyBean NotificationEmailEligibility eligibility;

    private UUID user;
    private UUID actor;
    private UUID workspace;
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
        var breaker = ReflectionTestUtils.getField(sender, "breaker");
        ReflectionTestUtils.invokeMethod(breaker, "reset");
        jdbc.update("DELETE FROM notification_email_outbox");
        jdbc.update("DELETE FROM notification_digest_runs");
        jdbc.update("DELETE FROM notification_preferences");
        user = createUser();
        actor = createUser();
        workspace = jdbc.queryForObject("""
                INSERT INTO workspaces(name,slug,owner_id) VALUES ('T062 test',?,?) RETURNING id
                """, UUID.class, "t062-" + user, actor);
        jdbc.update("""
                INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER'), (?,?,'MEMBER')
                """, workspace, user, workspace, actor);
        board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,position,assignee_id) VALUES (?,'<script>private</script>',0,?)
                RETURNING id
                """, UUID.class, column, user);
        when(transport.createMimeMessage()).thenAnswer(invocation -> new JavaMailSenderImpl().createMimeMessage());
        doAnswer(invocation -> {
            transport.send(invocation.getArgument(1, MimeMessage.class));
            return null;
        }).when(smtp).send(any(JavaMailSender.class), any(MimeMessage.class), anyLong());
    }

    @Test
    void onlyActiveVerifiedAccountsHaveADeliveryAddress() {
        assertThat(auth.findVerifiedEmail(user)).contains(user + "@example.test");
        jdbc.update("UPDATE users SET status = 'PENDING_VERIFICATION' WHERE id = ?", user);
        assertThat(auth.findVerifiedEmail(user)).isEmpty();
        jdbc.update("UPDATE users SET status = 'ACTIVE', email_verified_at = NULL WHERE id = ?", user);
        assertThat(auth.findVerifiedEmail(user)).isEmpty();
    }

    @Test
    void expiredFinalAttemptCountsAsProcessedWithoutAnotherHandoff() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "IMMEDIATE"))).isEqualTo(200);
        var event = assignment();
        events.publishEvent(event);
        jdbc.update("UPDATE notification_email_outbox SET attempts = 4 WHERE event_id = ?", event.eventId());
        var transaction = new TransactionTemplate(transactions);
        transaction.execute(status -> outbox.claim(Queue.IMMEDIATE, START, START.plusSeconds(2))).orElseThrow();
        NOW.set(START.plusSeconds(3));
        var failures = metrics.counter("devflow.notification.email", "mode", "immediate", "outcome", "failed");
        double before = failures.count();
        try (var ignored = org.slf4j.MDC.putCloseable("correlationId", "outer")) {
            assertThat(worker.process(Queue.IMMEDIATE)).isTrue();
            assertThat(org.slf4j.MDC.get("correlationId")).isEqualTo("outer");
        }
        assertThat(statusOf(event.eventId())).isEqualTo("FAILED");
        assertThat(failures.count()).isEqualTo(before + 1);
        assertThat(worker.process(Queue.IMMEDIATE)).isFalse();
        verify(transport, never()).send(any(MimeMessage.class));
    }

    @Test
    void settingsArePrivateCompleteAndConflictOnStaleWrites() throws Exception {
        mvc.perform(get(API + "/preferences")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/preferences").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.channels.MENTION.inApp").value(true))
                .andExpect(jsonPath("$.channels.MENTION.email").value("OFF"));
        var document = preferences(0, "America/New_York", false, "IMMEDIATE", "DAILY");
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json").content(document.replace("08:00", "8:00")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.digestTime").isString());
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json").content(document.replace("America/New_York", "Invalid/Zone")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.zoneId").isString());
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json").content(document.replace("America/New_York", "+01:00")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json").content(document.replaceFirst("\\{", "{\"userId\":\"" + actor + "\",")))
                .andExpect(status().isBadRequest());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> saveStatus(document));
            var second = executor.submit(() -> saveStatus(document));
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        }
        mvc.perform(get(API + "/preferences").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.channels.MENTION.email").value("DAILY"));
        mvc.perform(get(API + "/preferences").header("Authorization", bearer(actor)))
                .andExpect(jsonPath("$.version").value(0));
        mvc.perform(post(API + "/mute").header("Authorization", bearer(user)).contentType("application/json")
                        .content(muteBody(UUID.randomUUID(), "TASK", task, true)))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_mutes WHERE user_id = ?", Long.class, user))
                .isZero();
    }

    @Test
    void mentionPrecedenceAndMutesRetainAReceiptAcrossReplay() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", false, "IMMEDIATE", "IMMEDIATE"))).isEqualTo(200);
        var comment = comment();
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            events.publishEvent(comment);
            status.setRollbackOnly();
        });
        assertThat(count("notification_receipts", comment.eventId())).isZero();

        events.publishEvent(comment);
        events.publishEvent(comment);
        assertThat(count("notifications", comment.eventId())).isZero();
        assertThat(count("notification_receipts", comment.eventId())).isOne();
        assertThat(jdbc.queryForObject("SELECT category FROM notification_email_outbox WHERE event_id = ?",
                String.class, comment.eventId())).isEqualTo("MENTION");

        mute("BOARD", board, true);
        mute("TASK", task, false);
        mvc.perform(get(API + "/mute").header("Authorization", bearer(user)).param("workspaceId", workspace.toString())
                        .param("scope", "TASK").param("targetId", task.toString()))
                .andExpect(jsonPath("$.muted").value(false)).andExpect(jsonPath("$.effectiveMuted").value(true));

        var muted = comment();
        events.publishEvent(muted);
        mute("BOARD", board, false);
        events.publishEvent(muted);
        assertThat(count("notification_receipts", muted.eventId())).isOne();
        assertThat(count("notification_email_outbox", muted.eventId())).isZero();
        assertThat(statusOf(comment.eventId())).isEqualTo("CANCELLED");
        assertThat(worker.process(Queue.IMMEDIATE)).isFalse();
        verify(transport, never()).send(any(MimeMessage.class));
    }

    @Test
    void retryRunsOutsideTransactionsAndRechecksMembership() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "IMMEDIATE"))).isEqualTo(200);
        var first = assignment();
        events.publishEvent(first);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            throw new MailSendException("redaction@example.test");
        }).when(transport).send(any(MimeMessage.class));
        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();
        assertThat(statusOf(first.eventId())).isEqualTo("PENDING");

        var transaction = new TransactionTemplate(transactions);
        NOW.set(START.plusSeconds(42));
        var stale = transaction.execute(status -> outbox.claim(Queue.IMMEDIATE, NOW.get(), NOW.get().plusSeconds(2)))
                .orElseThrow();
        NOW.set(START.plusSeconds(45));
        var current = transaction.execute(status -> outbox.claim(Queue.IMMEDIATE, NOW.get(), NOW.get().plusSeconds(2)))
                .orElseThrow();
        assertThat(current.token()).isNotEqualTo(stale.token());
        assertThat(transaction.<Boolean>execute(status -> outbox.finish(stale, Status.SENT, NOW.get(), NOW.get(), false)))
                .isFalse();
        assertThat(transaction.<Boolean>execute(status -> outbox.finish(current, Status.PENDING, NOW.get(), NOW.get(), false)))
                .isTrue();

        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, user);
        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();
        assertThat(statusOf(first.eventId())).isEqualTo("CANCELLED");
        verify(transport).send(any(MimeMessage.class));
    }

    @Test
    void dailyPreviewAndConcurrentClaimUseTheSameEligibleItems() throws Exception {
        assertThat(saveStatus(preferences(0, "America/New_York", false, "IMMEDIATE", "DAILY"))).isEqualTo(200);
        var mention = comment();
        events.publishEvent(mention);
        events.publishEvent(assignment());
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.localDate").value("2026-11-01"))
                .andExpect(jsonPath("$.total").value(0));

        NOW.set(Instant.parse("2026-11-02T13:00:00Z"));
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.localDate").value("2026-11-02")).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].category").value("MENTION"));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(digests::claimDue);
            var second = executor.submit(digests::claimDue);
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_digest_runs WHERE recipient_id = ?",
                Long.class, user)).isOne();
        assertThat(worker.process(Queue.DIGEST)).isTrue();
        assertThat(statusOf(mention.eventId())).isEqualTo("SENT");
        assertThat(worker.process(Queue.DIGEST)).isFalse();
        verify(transport).send(any(MimeMessage.class));
    }

    @Test
    void digestPreviewKeepsExactTotalAcrossPagesAndSuppressesArchivedTasks() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", false, "OFF", "DAILY"))).isEqualTo(200);
        for (int item = 0; item < 101; item++) {
            events.publishEvent(comment());
        }
        NOW.set(Instant.parse("2026-11-02T08:00:00Z"));
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(101))
                .andExpect(jsonPath("$.items.length()").value(50)).andExpect(jsonPath("$.truncated").value(true));

        jdbc.update("UPDATE tasks SET is_archived = true, archived_at = CURRENT_TIMESTAMP WHERE id = ?", task);
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        assertThat(digests.claimDue()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_digest_runs WHERE recipient_id = ?",
                Long.class, user)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM notification_email_outbox WHERE recipient_id = ? AND status = 'CANCELLED'
                """, Long.class, user)).isEqualTo(101);
    }

    @Test
    void aFailedDigestClaimLeavesItsCutoffIntactAndDoesNotBlockOtherRecipients() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", false, "OFF", "DAILY"))).isEqualTo(200);
        events.publishEvent(comment());
        Instant due = Instant.parse("2026-11-02T08:00:00Z");
        jdbc.update("""
                INSERT INTO notification_preferences(user_id,digest_cutoff_at,next_due_at)
                VALUES (?,?,?)
                """, actor, START.atOffset(ZoneOffset.UTC), due.plusSeconds(1).atOffset(ZoneOffset.UTC));
        NOW.set(due.plusSeconds(5));
        doThrow(new org.springframework.transaction.TransactionTimedOutException("fixture"))
                .when(eligibility).currentBoards(eq(user), any());

        assertThat(digests.claimDue()).isTrue();
        assertThat(digests.claimDue()).isTrue();
        assertThat(digests.claimDue()).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT digest_cutoff_at FROM notification_preferences WHERE user_id = ?
                """, OffsetDateTime.class, user)).isEqualTo(START.atOffset(ZoneOffset.UTC));
        assertThat(jdbc.queryForObject("""
                SELECT next_due_at FROM notification_preferences WHERE user_id = ?
                """, OffsetDateTime.class, actor)).isAfter(due.plusSeconds(1).atOffset(ZoneOffset.UTC));
    }

    @Test
    void aFreshSchedulerKeepsTheCursorAcrossATimezoneChange() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", false, "OFF", "DAILY"))).isEqualTo(200);
        var first = comment();
        events.publishEvent(first);
        NOW.set(Instant.parse("2026-11-02T08:00:00Z"));
        assertThat(digests.claimDue()).isTrue();
        assertThat(worker.process(Queue.DIGEST)).isTrue();

        var second = comment();
        events.publishEvent(second);
        assertThat(saveStatus(preferences(1, "Asia/Tokyo", false, "OFF", "DAILY"))).isEqualTo(200);
        NOW.set(Instant.parse("2026-11-02T23:00:00Z"));
        var restarted = new NotificationDigests(preferenceStore, outbox, eligibility, settings, clock, metrics, transactions);
        assertThat(restarted.claimDue()).isTrue();
        assertThat(restarted.claimDue()).isFalse();
        assertThat(worker.process(Queue.DIGEST)).isTrue();
        assertThat(worker.process(Queue.DIGEST)).isFalse();

        assertThat(statusOf(first.eventId())).isEqualTo("SENT");
        assertThat(statusOf(second.eventId())).isEqualTo("SENT");
        assertThat(jdbc.queryForList("""
                SELECT local_date FROM notification_digest_runs WHERE recipient_id = ? ORDER BY local_date
                """, java.time.LocalDate.class, user)).containsExactly(
                java.time.LocalDate.parse("2026-11-02"), java.time.LocalDate.parse("2026-11-03"));
    }

    @Test
    void cleanupRemovesOnlyAgedTerminalRecordsAndOrphanedScopes() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", false, "IMMEDIATE", "OFF"))).isEqualTo(200);
        var aged = assignment();
        var current = assignment();
        events.publishEvent(aged);
        events.publishEvent(current);
        jdbc.update("UPDATE notification_email_outbox SET status = 'SENT', next_attempt_at = ? WHERE event_id = ?",
                OffsetDateTime.ofInstant(START.minusSeconds(31 * 86400L), ZoneOffset.UTC), aged.eventId());
        jdbc.update("UPDATE notification_receipts SET received_at = ? WHERE event_id IN (?, ?)",
                OffsetDateTime.ofInstant(START.minusSeconds(91 * 86400L), ZoneOffset.UTC),
                aged.eventId(), current.eventId());
        jdbc.update("DELETE FROM notifications WHERE event_id = ?", aged.eventId());
        cleanup.retain();
        assertThat(count("notification_email_outbox", aged.eventId())).isZero();
        assertThat(count("notification_receipts", aged.eventId())).isZero();
        assertThat(count("notification_email_outbox", current.eventId())).isOne();
        assertThat(count("notification_receipts", current.eventId())).isOne();

        mute("TASK", task, true);
        jdbc.update("DELETE FROM tasks WHERE id = ?", task);
        cleanup.removeOrphans();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_mutes WHERE user_id = ?",
                Long.class, user)).isZero();

        mute("BOARD", board, true);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                events.publishEvent(new WorkspaceDeletedEvent(workspace, actor, NOW.get())));
        assertThat(count("notification_email_outbox", current.eventId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_mutes WHERE workspace_id = ?",
                Long.class, workspace)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aMuteOrOptOutCommittedAfterDigestClaimPreventsSmtpHandoff(boolean muteTask) throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "DAILY"))).isEqualTo(200);
        var mention = comment();
        events.publishEvent(mention);
        NOW.set(Instant.parse("2026-11-02T08:00:00Z"));
        assertThat(digests.claimDue()).isTrue();

        when(transport.createMimeMessage()).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("SELECT status FROM notification_digest_runs WHERE recipient_id = ?",
                    String.class, user)).isEqualTo("PROCESSING");
            if (muteTask) {
                mute("TASK", task, true);
            } else {
                assertThat(saveStatus(preferences(1, "UTC", true, "IMMEDIATE", "OFF"))).isEqualTo(200);
            }
            assertThat(statusOf(mention.eventId())).isEqualTo("CANCELLED");
            return new JavaMailSenderImpl().createMimeMessage();
        });

        assertThat(worker.process(Queue.DIGEST)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM notification_digest_runs WHERE recipient_id = ?",
                String.class, user)).isEqualTo("CANCELLED");
        verify(smtp, never()).send(any(JavaMailSender.class), any(MimeMessage.class), anyLong());
    }

    @Test
    void aTaskMovedIntoAMutedBoardIsSuppressedBeforeRetry() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "OFF"))).isEqualTo(200);
        UUID mutedBoard = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'muted') RETURNING id",
                UUID.class, workspace);
        UUID mutedColumn = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, mutedBoard);
        mute("BOARD", mutedBoard, true);
        var event = assignment();
        events.publishEvent(event);
        doThrow(new MailSendException("provider offline")).when(transport).send(any(MimeMessage.class));
        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

        jdbc.update("UPDATE tasks SET column_id = ? WHERE id = ?", mutedColumn, task);
        NOW.set(START.plusSeconds(42));
        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();
        assertThat(statusOf(event.eventId())).isEqualTo("CANCELLED");
        verify(transport).send(any(MimeMessage.class));
    }

    @Test
    void previewThrottleDoesNotSpendTheMutationQuota() throws Exception {
        for (int attempt = 0; attempt < 10; attempt++) {
            mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user))).andExpect(status().isOk());
        }
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "OFF"))).isEqualTo(200);
    }

    @Test
    void linkedSummaryAddsNothingAndTheHeldAlertSendsOneItemWithItsEmail() throws Exception {
        assertThat(saveStatus(preferences(0, "UTC", true, "IMMEDIATE", "OFF"))).isEqualTo(200);
        UUID pipeline = UUID.randomUUID();
        UUID eventId = CiTaskFailedEvent.idFor(pipeline, task);
        events.publishEvent(new CiFailureSummarizedEvent(pipeline.toString(), "private", task));
        assertThat(count("notifications", eventId)).isZero();
        assertThat(count("notification_email_outbox", eventId)).isZero();
        events.publishEvent(new CiTaskFailedEvent(eventId, workspace, UUID.randomUUID(), pipeline, task,
                UUID.randomUUID(), NOW.get()));
        events.publishEvent(new io.devflow.common.event.CiAnalysisFinishedEvent(
                workspace, pipeline, List.of(task), "READY", false, NOW.get()));
        ciAlerts.sweep();
        assertThat(count("notifications", eventId)).isOne();
        assertThat(count("notification_email_outbox", eventId)).isOne();
        doThrow(new MailSendException("provider offline")).when(transport).send(any(MimeMessage.class));
        jdbc.update("UPDATE notification_email_outbox SET attempts = 4 WHERE event_id = ?", eventId);
        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();
        assertThat(statusOf(eventId)).isEqualTo("FAILED");
    }

    private String statusOf(UUID event) {
        return jdbc.queryForObject("SELECT status FROM notification_email_outbox WHERE event_id = ?", String.class, event);
    }

    private long count(String table, UUID event) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE event_id = ?", Long.class, event);
    }

    private TaskAssignedEvent assignment() {
        return new TaskAssignedEvent(UUID.randomUUID(), workspace, board, task, user, actor, UUID.randomUUID(), NOW.get());
    }

    private TaskCommentedEvent comment() {
        UUID id = UUID.randomUUID();
        return new TaskCommentedEvent(task, board, workspace, "T-062", id, id, actor, user,
                List.of(user), "<img src=x onerror=alert(1)> secret", NOW.get());
    }

    private int saveStatus(String document) throws Exception {
        return mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                .contentType("application/json").content(document)).andReturn().getResponse().getStatus();
    }

    private void mute(String scope, UUID target, boolean muted) throws Exception {
        mvc.perform(post(API + "/mute").header("Authorization", bearer(user)).contentType("application/json")
                .content(muteBody(workspace, scope, target, muted))).andExpect(status().isNoContent());
    }

    private static String muteBody(UUID workspace, String scope, UUID target, boolean muted) {
        return """
                {"workspaceId":"%s","scope":"%s","targetId":"%s","muted":%s}
                """.formatted(workspace, scope, target, muted);
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@example.test", 0);
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id,email,full_name,password_hash,status,email_verified_at)
                VALUES (?,?,'Test','fixture','ACTIVE',?)
                """, id, id + "@example.test", OffsetDateTime.ofInstant(START, ZoneOffset.UTC));
        return id;
    }

    private static String preferences(long version, String zone, boolean mentionInApp, String immediate, String mention) {
        return """
                {"version":%s,"zoneId":"%s","digestTime":"08:00","channels":{
                  "ASSIGNMENT":{"inApp":true,"email":"%s"},
                  "COMMENT":{"inApp":true,"email":"IMMEDIATE"},
                  "MENTION":{"inApp":%s,"email":"%s"},
                  "CI_FAILURE":{"inApp":true,"email":"%s"},
                  "DEADLINE_RISK":{"inApp":true,"email":"OFF"}
                }}
                """.formatted(version, zone, immediate, mentionInApp, mention, immediate);
    }
}
