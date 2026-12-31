package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.GitPrMergedEvent;
import io.devflow.common.event.GitPrOpenedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.TaskGitActivityChangedEvent;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Target;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;

/**
 * T-063 Task 3.3: the four enqueue listeners, with trap C5 and the independence rule.
 *
 * <p>Every case drives the listener directly against mocked collaborators, so the assertions are about
 * the enqueue decision itself: which destinations receive a row, which event identity is used for
 * deduplication, and that an unresolvable task is counted as {@code skipped} rather than a provider
 * failure. The user-preference tables are never consulted, by construction (no such collaborator).
 */
class ChatWebhookEventListenersTest {
    private static final Instant OCCURRED = Instant.parse("2026-12-14T09:00:00Z");
    private static final UUID WORKSPACE = UUID.fromString("6c630000-0000-4000-8000-000000000001");
    private static final UUID BOARD = UUID.fromString("6c630000-0000-4000-8000-000000000002");
    private static final UUID TASK = UUID.fromString("6c630000-0000-4000-8000-000000000003");
    private static final UUID DESTINATION = UUID.fromString("6c630000-0000-4000-8000-000000000004");
    private static final UUID OTHER_DESTINATION = UUID.fromString("6c630000-0000-4000-8000-000000000005");
    private static final UUID EVENT = UUID.fromString("6c630000-0000-4000-8000-000000000006");
    private static final UUID CORRELATION = UUID.fromString("6c630000-0000-4000-8000-000000000007");

    private final BoardApi board = mock(BoardApi.class);
    private final ChatWebhookDeliveryStore store = mock(ChatWebhookDeliveryStore.class);
    private final ChatWebhookRenderer renderer = mock(ChatWebhookRenderer.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final TransactionOperations transactions = mock(TransactionOperations.class);
    private ChatWebhookEventListeners listeners;

    @BeforeEach
    void setUp() {
        listeners = new ChatWebhookEventListeners(board, store, renderer, new ChatWebhookMetrics(metrics), transactions,
                new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));
        when(transactions.execute(any())).thenAnswer(invocation ->
                ((org.springframework.transaction.support.TransactionCallback<?>) invocation.getArgument(0))
                        .doInTransaction(mock(org.springframework.transaction.TransactionStatus.class)));
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, null, true)));
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, BOARD, "Fixture task", "TODO",
                null, null)));
        when(renderer.render(any(), any())).thenReturn("{\"text\":\"fixture\"}");
        when(store.targets(eq(WORKSPACE), any())).thenReturn(List.of(
                new Target(DESTINATION, ChatWebhookPlatform.SLACK),
                new Target(OTHER_DESTINATION, ChatWebhookPlatform.DISCORD)));
        when(store.enqueue(any(), any(), any(), any(), any(), any(), anyString(), any())).thenReturn(true);
    }

    private double delivery(String outcome) {
        return metrics.find(ChatWebhookMetrics.DELIVERY).tag("outcome", outcome).counters().stream()
                .mapToDouble(io.micrometer.core.instrument.Counter::count).sum();
    }

    @Test
    void aCiFailureEnqueuesOneRowPerSubscribedDestinationWithTheProducerIdentity() {
        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        verify(store, times(2)).enqueue(any(), eq(WORKSPACE), eq(EVENT), eq("ci.task_failed"), eq(TASK),
                eq(CORRELATION), anyString(), any());
        verify(store).targets(WORKSPACE, ChatWebhookEventFamily.CI_FAILURE);
    }

    @Test
    void anUnsubscribedFamilyProducesNoRow() {
        when(store.targets(eq(WORKSPACE), any())).thenReturn(List.of());

        listeners.on(new GitPrOpenedEvent(TASK, "https://git.example.test/acme/pull/1", "acme/checkout", null,
                OCCURRED, EVENT, UUID.randomUUID(), WORKSPACE));

        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), anyString(), any());
        verifyNoInteractions(renderer);
    }

    @Test
    void aNonTransitionPrUpdateIsNotAWebhookEvent() {
        // Edited/reopened/synchronised PRs publish only TaskGitActivityChangedEvent, which this listener
        // does not subscribe to; the class therefore has no handler that could enqueue a row.
        var handlers = java.util.Arrays.stream(ChatWebhookEventListeners.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(
                        org.springframework.transaction.event.TransactionalEventListener.class))
                .map(java.lang.reflect.Method::getParameterTypes)
                .toList();

        assertThat(handlers).noneMatch(parameters -> parameters.length == 1
                && parameters[0].equals(TaskGitActivityChangedEvent.class));
        // CI failures reach this class through CiAlertHold, which holds them for the analysis.
        assertThat(handlers).hasSize(3);
    }

    @Test
    void aSprintOnlyDeadlineRiskFlagIsSkippedWithoutTouchingBoardOrDestinations() {
        listeners.on(new RiskDeadlineFlaggedEvent(null, UUID.randomUUID(), "Sprint is behind", 
                RiskDeadlineFlaggedEvent.Severity.HIGH, OCCURRED));

        verify(board, never()).findTaskContext(any());
        verify(store, never()).targets(any(), any());
        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), anyString(), any());
        assertThat(delivery("skipped")).isEqualTo(1.0);
    }

    @Test
    void aDeadlineRiskFlagWithoutAWorkspaceResolvesItAndDerivesADeterministicEventId() {
        var flag = new RiskDeadlineFlaggedEvent(TASK, null, "Behind pace", RiskDeadlineFlaggedEvent.Severity.MEDIUM,
                OCCURRED);

        listeners.on(flag);
        listeners.on(flag);

        var eventId = ArgumentCaptor.forClass(UUID.class);
        verify(store, times(4)).enqueue(any(), eq(WORKSPACE), eventId.capture(), eq("risk.deadline_flagged"),
                eq(TASK), any(), anyString(), any());
        assertThat(eventId.getAllValues()).containsOnly(eventId.getValue());
        assertThat(eventId.getValue()).isNotNull();
    }

    @Test
    void aLegacyPrEventWithoutAWorkspaceResolvesItFromTheTaskContext() {
        var legacy = new GitPrOpenedEvent(TASK, "https://git.example.test/acme/pull/2", "acme/checkout", OCCURRED);

        listeners.on(legacy);

        verify(board).findTaskContext(TASK);
        verify(store, times(2)).enqueue(any(), eq(WORKSPACE), any(), eq("git.pr_opened"), eq(TASK), any(),
                anyString(), any());
    }

    @Test
    void aPrEventWithAWorkspaceStillUsesTheProducerEventIdForDeduplication() {
        listeners.on(new GitPrMergedEvent(TASK, "https://git.example.test/acme/pull/3", "acme/checkout", null,
                OCCURRED, EVENT, UUID.randomUUID(), WORKSPACE));

        verify(store, times(2)).enqueue(any(), eq(WORKSPACE), eq(EVENT), eq("git.pr_merged"), eq(TASK),
                any(), anyString(), any());
    }

    @Test
    void aDuplicateEventKeepsExactlyOneRow() {
        when(store.enqueue(any(), any(), any(), any(), any(), any(), anyString(), any()))
                .thenReturn(true, false, true, false);

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));
        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        // Four insert attempts for two destinations across two replays; the unique index keeps one each.
        verify(store, times(4)).enqueue(any(), eq(WORKSPACE), eq(EVENT), eq("ci.task_failed"), eq(TASK),
                eq(CORRELATION), anyString(), any());
        assertThat(delivery("sent")).isZero();
    }

    @Test
    void anUnresolvableTaskIsCountedAsSkippedAndEnqueuesNothing() {
        when(board.findTaskContext(TASK)).thenReturn(Optional.empty());

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        verify(store, never()).targets(any(), any());
        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), anyString(), any());
        assertThat(delivery("skipped")).isEqualTo(1.0);
        assertThat(delivery("failed")).isZero();
    }

    @Test
    void aTaskThatMovedToAnotherWorkspaceIsSkippedRatherThanDelivered() {
        UUID otherWorkspace = UUID.fromString("6c630000-0000-4000-8000-0000000000a1");
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(otherWorkspace, BOARD, null, true)));

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), anyString(), any());
        assertThat(delivery("skipped")).isEqualTo(1.0);
    }

    @Test
    void anInactiveTaskIsSkipped() {
        when(board.findTaskContext(TASK)).thenReturn(Optional.of(new TaskContext(WORKSPACE, BOARD, null, false)));

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        verify(store, never()).enqueue(any(), any(), any(), any(), any(), any(), anyString(), any());
        assertThat(delivery("skipped")).isEqualTo(1.0);
    }

    @Test
    void aBoardFailureIsCountedAsAFailureWithoutAnUnhandledException() {
        when(board.findTaskContext(TASK)).thenThrow(new IllegalStateException("board down"));

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        assertThat(delivery("failed")).isEqualTo(1.0);
    }

    @Test
    void theEnqueuedPayloadIsRenderedBeforeInsertSoNoLaterReadIsNeeded() {
        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        verify(renderer, times(2)).render(any(), any());
        var payload = ArgumentCaptor.forClass(String.class);
        verify(store, times(2)).enqueue(any(), any(), any(), any(), any(), any(), payload.capture(), any());
        assertThat(payload.getAllValues()).containsOnly("{\"text\":\"fixture\"}");
    }

    @Test
    void aWorkspaceWithoutDestinationsIsCountedAsSkipped() {
        when(store.targets(eq(WORKSPACE), any())).thenReturn(List.of());

        listeners.on(new CiTaskFailedEvent(EVENT, WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), TASK,
                CORRELATION, OCCURRED));

        assertThat(delivery("skipped")).isEqualTo(1.0);
        assertThat(delivery("sent")).isZero();
    }

    @Test
    void theRepositoryAndPullRequestLinkCarryIntoTheRenderedMessage() {
        listeners.on(new GitPrOpenedEvent(TASK, "https://git.example.test/acme/pull/9", "acme/checkout", null,
                OCCURRED, EVENT, UUID.randomUUID(), WORKSPACE));

        var message = ArgumentCaptor.forClass(ChatWebhookMessage.class);
        verify(renderer, atLeastOnce()).render(any(), message.capture());
        assertThat(message.getValue().repository()).isEqualTo("acme/checkout");
        assertThat(message.getValue().repositoryLink()).isEqualTo("https://git.example.test/acme/pull/9");
        assertThat(message.getValue().boardId()).isEqualTo(BOARD);
    }

    private static org.mockito.verification.VerificationMode atLeastOnce() {
        return org.mockito.Mockito.atLeastOnce();
    }

    @Test
    void theListenerHasNoDependencyOnUserPreferencesMutesOrEmailChannels() {
        var names = java.util.Arrays.stream(ChatWebhookEventListeners.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getType)
                .map(Class::getSimpleName)
                .toList();

        assertThat(names).noneMatch(name -> name.startsWith("NotificationPreference")
                || name.startsWith("NotificationSettings") || name.startsWith("NotificationEmail"));
    }
}
