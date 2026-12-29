package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationEmailStore.Claim;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.devflow.notification.internal.NotificationEmailStore.Queue;
import io.devflow.notification.internal.NotificationEmailStore.Status;
import io.devflow.notification.internal.NotificationPreferenceStore.Schedule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class NotificationEmailWorkerTest {
    private final Instant now = Instant.parse("2026-12-14T15:00:00Z");
    private final UUID user = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final NotificationEmailStore outbox = mock(NotificationEmailStore.class);
    private final NotificationEmailEligibility eligibility = mock(NotificationEmailEligibility.class);
    private final NotificationSmtpTransport smtp = mock(NotificationSmtpTransport.class);
    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final BoardApi boards = mock(BoardApi.class);
    private final NotificationEmailWorker worker;
    private final AtomicBoolean settingCommitted = new AtomicBoolean();

    NotificationEmailWorkerTest() {
        var auth = mock(AuthApi.class);
        when(auth.findVerifiedEmail(user)).thenReturn(Optional.of("fixture@example.test"));
        when(mail.createMimeMessage()).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            // A settings request commits while the sender prepares to hand the delivery to SMTP.
            settingCommitted.set(true);
            return new JavaMailSenderImpl().createMimeMessage();
        });
        var metrics = new SimpleMeterRegistry();
        var sender = new NotificationEmailSender(auth, () -> mail, smtp, metrics,
                "https://app.example.test", "devflow@example.test", false);
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var preferences = mock(NotificationPreferenceStore.class);
        when(preferences.lock(user)).thenReturn(new Schedule(user, 0, ZoneOffset.UTC, LocalTime.of(8, 0), null, null,
                true, false, LocalTime.of(22, 0), LocalTime.of(7, 0), true, null, "en"));
        worker = new NotificationEmailWorker(preferences, outbox, eligibility, sender,
                Clock.fixed(now, ZoneOffset.UTC), metrics, new DataSourceTransactionManager(dataSource), boards);
    }

    @Test
    void cancellingTheOnlyItemAfterClaimSuppressesTheDigestEvenWhileTheRunTokenIsCurrent() {
        Claim run = claim(Queue.DIGEST);
        Intent item = intent(EmailMode.DAILY);
        when(outbox.digestBatch(eq(run.id()), isNull())).thenAnswer(
                invocation -> settingCommitted.get() ? List.of() : List.of(item));

        assertThat(worker.process(Queue.DIGEST)).isTrue();

        verify(outbox).finish(run, Status.CANCELLED, now, now, false);
        verifyNoInteractions(smtp);
    }

    @Test
    void partialCancellationKeepsOnlyTheRemainingDigestItemsAndCounts() throws Exception {
        Claim run = claim(Queue.DIGEST);
        Intent removed = intent(EmailMode.DAILY);
        Intent kept = intent(EmailMode.DAILY);
        titled(removed, workspace, "Removed task");
        titled(kept, workspace, "Kept task");
        when(eligibility.currentBoards(user, List.of(kept))).thenReturn(Map.of(kept.id(), board));
        when(outbox.digestBatch(eq(run.id()), isNull())).thenAnswer(
                invocation -> settingCommitted.get() ? List.of(kept) : List.of(removed, kept));
        when(outbox.digestBatch(eq(run.id()), any(Intent.class))).thenReturn(List.of());

        assertThat(worker.process(Queue.DIGEST)).isTrue();

        var payload = ArgumentCaptor.forClass(MimeMessage.class);
        verify(smtp).send(eq(mail), payload.capture(), anyLong());
        var body = (Multipart) payload.getValue().getContent();
        assertThat(body.getBodyPart(0).getContent().toString())
                .contains("Comment mention (1)", "Comment mention: Kept task — ", kept.task().toString())
                .doesNotContain(removed.task().toString(), "Removed task");
    }

    @Test
    void anUnreadableTitleNeverStopsOrDelaysTheEmail() throws Exception {
        Claim job = claim(Queue.IMMEDIATE);
        Intent item = intent(EmailMode.IMMEDIATE);
        when(outbox.immediate(job)).thenReturn(Optional.of(item));
        when(eligibility.currentBoard(item)).thenReturn(Optional.of(board));
        when(boards.findTask(item.task())).thenThrow(new NotificationOwnerAnswers.Unavailable("board is down"));

        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

        assertThat(sentText()).startsWith("Comment mention — https://app.example.test/");
        verify(outbox).finish(job, Status.SENT, now, now, false);
    }

    @Test
    void aTitleFromAnotherWorkspaceIsLeftOut() throws Exception {
        Claim job = claim(Queue.IMMEDIATE);
        Intent item = intent(EmailMode.IMMEDIATE);
        when(outbox.immediate(job)).thenReturn(Optional.of(item));
        when(eligibility.currentBoard(item)).thenReturn(Optional.of(board));
        titled(item, UUID.randomUUID(), "Foreign task");

        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

        assertThat(sentText()).startsWith("Comment mention — ").doesNotContain("Foreign");
    }

    private void titled(Intent item, UUID owner, String title) {
        when(boards.findTask(item.task())).thenReturn(Optional.of(
                new TaskSummary(item.task(), owner, title, "To Do", null, null, List.of())));
    }

    private String sentText() throws Exception {
        var payload = ArgumentCaptor.forClass(MimeMessage.class);
        verify(smtp).send(eq(mail), payload.capture(), anyLong());
        return ((Multipart) payload.getValue().getContent()).getBodyPart(0).getContent().toString();
    }

    @Test
    void immediateOptOutBeforeHandoffFencesTheClaim() {
        Claim job = claim(Queue.IMMEDIATE);
        Intent item = intent(EmailMode.IMMEDIATE);
        when(outbox.immediate(job)).thenReturn(Optional.of(item));
        when(eligibility.currentBoard(item)).thenReturn(Optional.of(board));
        when(outbox.current(eq(job), any(Instant.class))).thenAnswer(invocation -> !settingCommitted.get());

        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

        verifyNoInteractions(smtp);
    }

    @Test
    void relayAuthenticationFailureRetriesWithBackoffAndOpensTheBreakerAcrossJobs() {
        Intent item = intent(EmailMode.IMMEDIATE);
        when(eligibility.currentBoard(item)).thenReturn(Optional.of(board));
        doThrow(new MailAuthenticationException("private auth response"))
                .when(smtp).send(eq(mail), any(MimeMessage.class), anyLong());

        for (int attempt = 0; attempt < 3; attempt++) {
            Claim job = claim(Queue.IMMEDIATE);
            when(outbox.immediate(job)).thenReturn(Optional.of(item));

            assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

            verify(outbox).finish(eq(job), eq(Status.PENDING),
                    argThat(next -> !next.isBefore(now.plusSeconds(30)) && !next.isAfter(now.plusSeconds(37))),
                    eq(now), eq(false));
        }

        Claim deferred = claim(Queue.IMMEDIATE);
        when(outbox.immediate(deferred)).thenReturn(Optional.of(item));

        assertThat(worker.process(Queue.IMMEDIATE)).isTrue();

        verify(outbox).finish(deferred, Status.PENDING, now.plusSeconds(60), now, true);
        verify(smtp, times(3)).send(eq(mail), any(MimeMessage.class), anyLong());
    }

    private Claim claim(Queue queue) {
        var claim = new Claim(queue, UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(), 1,
                now, now.plusSeconds(120));
        when(outbox.claim(eq(queue), eq(now), any(Instant.class))).thenReturn(Optional.of(claim));
        when(outbox.current(eq(claim), any(Instant.class))).thenReturn(true);
        return claim;
    }

    private Intent intent(EmailMode mode) {
        return new Intent(UUID.randomUUID(), user, workspace, board, UUID.randomUUID(), Category.MENTION, mode,
                now, now, UUID.randomUUID());
    }
}
