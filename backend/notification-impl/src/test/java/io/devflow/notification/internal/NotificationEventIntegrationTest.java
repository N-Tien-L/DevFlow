package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.*;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringJUnitConfig(NotificationEventIntegrationTest.Config.class)
class NotificationEventIntegrationTest {
    static final UUID TASK = UUID.randomUUID(), WORKSPACE = UUID.randomUUID(), RECIPIENT = UUID.randomUUID();
    static final UUID ACTOR = UUID.randomUUID();
    @Autowired ApplicationEventPublisher publisher;
    @Autowired BoardApi board;
    @Autowired AuthApi auth;
    @Autowired NotificationService service;
    @Autowired DataSourceTransactionManager manager;

    @BeforeEach void setup() {
        reset(board, auth, service);
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "secret", "TODO", RECIPIENT, null)));
        when(auth.isWorkspaceMember(RECIPIENT, WORKSPACE)).thenReturn(true);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    static Stream<DevFlowEvent> events() {
        return Stream.of(
            new TaskCreatedEvent(TASK, WORKSPACE, "secret", UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), ACTOR, Instant.now()),
            new TaskStatusChangedEvent(TASK, "Todo", "Done", TaskStatusChangedEvent.StatusChangeCause.MANUAL,
                    UUID.randomUUID(), WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), "TODO", "DONE",
                    UUID.randomUUID(), UUID.randomUUID(), ACTOR, Instant.now()),
            new GitPrOpenedEvent(TASK, "https://example.test/pr/1", "private/repo", ACTOR, Instant.now()),
            new GitPrMergedEvent(TASK, "https://example.test/pr/1", "private/repo", ACTOR, Instant.now()),
            new CiFailureSummarizedEvent("pipeline", "secret", TASK),
            new RiskDeadlineFlaggedEvent(TASK, null, "secret", RiskDeadlineFlaggedEvent.Severity.HIGH));
    }

    @ParameterizedTest @MethodSource("events")
    void eachEventIsDeliveredAfterCommitToAssignee(DevFlowEvent event) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            publisher.publishEvent(event);
            verifyNoInteractions(service);
        });
        verify(service).deliver(eq(RECIPIENT), any(UUID.class), eq(WORKSPACE), eq(TASK),
                eq(event.eventType()), anyString(), anyString());
    }

    @ParameterizedTest @MethodSource("events")
    void noneOfTheSixEventsNotifyTheActor(DevFlowEvent event) {
        UUID actor = event instanceof TaskCreatedEvent e ? e.actorId()
                : event instanceof TaskStatusChangedEvent e ? e.actorId()
                : event instanceof GitPrOpenedEvent e ? e.actorId()
                : event instanceof GitPrMergedEvent e ? e.actorId() : RECIPIENT;
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "task", "TODO", actor, null)));
        if (actor.equals(RECIPIENT)) {
            AuthenticatedActor principal = () -> RECIPIENT;
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        }
        publisher.publishEvent(event);
        verifyNoInteractions(service);
    }

    @ParameterizedTest @MethodSource("events")
    void rolledBackEventsAreNotDelivered(DevFlowEvent event) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            publisher.publishEvent(event);
            status.setRollbackOnly();
        });
        verifyNoInteractions(service);
    }

    @ParameterizedTest @MethodSource("events")
    void legacyReplayUsesTheSameIdAndExplicitIdsArePreserved(DevFlowEvent event) {
        publisher.publishEvent(event);
        publisher.publishEvent(event);
        ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
        verify(service, times(2)).deliver(eq(RECIPIENT), ids.capture(), eq(WORKSPACE), eq(TASK),
                eq(event.eventType()), anyString(), anyString());
        assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
        if (event instanceof TaskCreatedEvent e) { assertThat(ids.getValue()).isEqualTo(e.eventId()); }
        if (event instanceof TaskStatusChangedEvent e) { assertThat(ids.getValue()).isEqualTo(e.eventId()); }
    }

    @Test void supportsBoardPublisherThatEmitsInsideAfterCommit() {
        new TransactionTemplate(manager).executeWithoutResult(status ->
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { publisher.publishEvent(events().findFirst().orElseThrow()); }
            }));
        verify(service).deliver(eq(RECIPIENT), any(), eq(WORKSPACE), eq(TASK), anyString(), anyString(), anyString());
    }

    static Stream<DevFlowEvent> selfAuthoredGitEvents() {
        return Stream.of(
                new GitPrOpenedEvent(TASK, "https://example.test/pr/1", "repo", RECIPIENT, Instant.now()),
                new GitPrMergedEvent(TASK, "https://example.test/pr/1", "repo", RECIPIENT, Instant.now()));
    }

    @ParameterizedTest @MethodSource("selfAuthoredGitEvents")
    void gitActorIsExcludedWithoutSecurityContext(DevFlowEvent event) {
        SecurityContextHolder.clearContext();
        new TransactionTemplate(manager).executeWithoutResult(status -> publisher.publishEvent(event));
        verifyNoInteractions(service);
    }

    static Stream<DevFlowEvent> unknownGitActors() {
        Instant occurredAt = Instant.parse("2026-10-24T12:00:00Z");
        return Stream.of(
                new GitPrOpenedEvent(TASK, "https://example.test/pr/1", "repo", occurredAt),
                new GitPrMergedEvent(TASK, "https://example.test/pr/1", "repo", occurredAt));
    }

    @ParameterizedTest @MethodSource("unknownGitActors")
    void unknownGitActorDoesNotUseTheRequestPrincipal(DevFlowEvent event) {
        AuthenticatedActor principal = () -> RECIPIENT;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        publisher.publishEvent(event);
        verify(service).deliver(eq(RECIPIENT), any(), eq(WORKSPACE), eq(TASK), eq(event.eventType()), anyString(), anyString());
    }

    @Test void gitStatusChangeDoesNotUseTheRequestPrincipal() {
        // A GIT transition has no actor; a principal on the publishing thread must not be mistaken for one.
        AuthenticatedActor principal = () -> RECIPIENT;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        TaskStatusChangedEvent event = new TaskStatusChangedEvent(TASK, "Todo", "In Progress",
                TaskStatusChangedEvent.StatusChangeCause.GIT, UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                UUID.randomUUID(), "TODO", "IN_PROGRESS", UUID.randomUUID(), UUID.randomUUID(), null, Instant.now());
        publisher.publishEvent(event);
        verify(service).deliver(eq(RECIPIENT), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq(event.eventType()), anyString(), anyString());
    }

    @ParameterizedTest @MethodSource("unknownGitActors")
    void preservesGitFallbackIdsAcrossActorEnrichment(DevFlowEvent legacy) {
        DevFlowEvent enriched = legacy instanceof GitPrOpenedEvent e
                ? new GitPrOpenedEvent(e.taskId(), e.prUrl(), e.repo(), ACTOR, e.occurredAt())
                : new GitPrMergedEvent(TASK, "https://example.test/pr/1", "repo", ACTOR, legacy.occurredAt());
        publisher.publishEvent(legacy);
        publisher.publishEvent(enriched);
        var ids = ArgumentCaptor.forClass(UUID.class);
        verify(service, times(2)).deliver(eq(RECIPIENT), ids.capture(), eq(WORKSPACE), eq(TASK),
                eq(legacy.eventType()), anyString(), anyString());
        assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
    }

    @Test void failureIsContainedAndNextEventStillRuns() {
        doThrow(new IllegalStateException("sensitive content")).doNothing().when(service)
                .deliver(any(), any(), any(), any(), anyString(), anyString(), anyString());
        assertThatCode(() -> new TransactionTemplate(manager).executeWithoutResult(status ->
                publisher.publishEvent(events().findFirst().orElseThrow()))).doesNotThrowAnyException();
        publisher.publishEvent(events().findFirst().orElseThrow());
        verify(service, times(2)).deliver(any(), any(), any(), any(), anyString(), anyString(), anyString());
    }

    @Test void commentMentionsAndAssigneeReceiveDistinctAlerts() {
        UUID mentioned = UUID.randomUUID();
        when(auth.isWorkspaceMember(mentioned, WORKSPACE)).thenReturn(true);
        TaskCommentedEvent event = commentEvent(RECIPIENT, List.of(mentioned));

        publisher.publishEvent(event);

        verify(service).deliver(eq(mentioned), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.comment_mentioned"), anyString(), contains("Please review the change"));
        verify(service).deliver(eq(RECIPIENT), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.commented"), anyString(), contains("Please review the change"));
    }

    @Test void mentionedAssigneeReceivesOnlyTheMentionAlert() {
        when(auth.isWorkspaceMember(RECIPIENT, WORKSPACE)).thenReturn(true);
        TaskCommentedEvent event = commentEvent(RECIPIENT, List.of(RECIPIENT));

        publisher.publishEvent(event);

        verify(service, times(1)).deliver(eq(RECIPIENT), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.comment_mentioned"), anyString(), anyString());
        verify(service, never()).deliver(any(), any(), any(), any(), eq("task.commented"),
                anyString(), anyString());
    }

    @Test void actorIsExcludedAndFormerMembersAreSkipped() {
        UUID formerMember = UUID.randomUUID();
        TaskCommentedEvent event = commentEvent(ACTOR, List.of(ACTOR, formerMember));

        publisher.publishEvent(event);

        verifyNoInteractions(service);
    }

    @Test void oneRecipientFailureDoesNotBlockTheOtherCommentAlert() {
        UUID mentioned = UUID.randomUUID();
        when(auth.isWorkspaceMember(mentioned, WORKSPACE)).thenReturn(true);
        doThrow(new IllegalStateException("realtime unavailable")).when(service)
                .deliver(eq(mentioned), any(), any(), any(), anyString(), anyString(), anyString());
        TaskCommentedEvent event = commentEvent(RECIPIENT, List.of(mentioned));

        assertThatCode(() -> publisher.publishEvent(event)).doesNotThrowAnyException();

        verify(service).deliver(eq(RECIPIENT), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.commented"), anyString(), anyString());
    }

    @Test void repeatedCommentEventDeliveryPreservesTheStableEventId() {
        UUID mentioned = UUID.randomUUID();
        when(auth.isWorkspaceMember(mentioned, WORKSPACE)).thenReturn(true);
        TaskCommentedEvent event = commentEvent(RECIPIENT, List.of(mentioned));

        publisher.publishEvent(event);
        publisher.publishEvent(event);

        var ids = ArgumentCaptor.forClass(UUID.class);
        verify(service, times(4)).deliver(any(), ids.capture(), eq(WORKSPACE), eq(TASK),
                anyString(), anyString(), anyString());
        assertThat(ids.getAllValues()).containsOnly(event.eventId());
        assertThat(event.eventId()).isEqualTo(event.commentId());
    }

    private static TaskCommentedEvent commentEvent(UUID assigneeId, List<UUID> mentioned) {
        UUID commentId = UUID.randomUUID();
        return new TaskCommentedEvent(TASK, UUID.randomUUID(), WORKSPACE, "T-007", commentId, commentId, ACTOR,
                assigneeId, mentioned, "Please review the change", Instant.now());
    }

    @Test void missingTaskAssigneeMembershipAndSprintOnlyEventsAreSkipped() {
        when(auth.isWorkspaceMember(RECIPIENT, WORKSPACE)).thenReturn(false);
        publisher.publishEvent(events().findFirst().orElseThrow());
        when(board.findTask(TASK)).thenReturn(Optional.empty());
        publisher.publishEvent(events().findFirst().orElseThrow());
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "task", "TODO", null, null)));
        publisher.publishEvent(events().findFirst().orElseThrow());
        publisher.publishEvent(new RiskDeadlineFlaggedEvent(null, UUID.randomUUID(), "risk", RiskDeadlineFlaggedEvent.Severity.HIGH));
        publisher.publishEvent(new CiFailureSummarizedEvent("run", "summary", null));
        verifyNoInteractions(service);
    }

    static Stream<DevFlowEvent> watcherEvents() {
        return Stream.of(
                new TaskStatusChangedEvent(TASK, "Todo", "In Progress", TaskStatusChangedEvent.StatusChangeCause.MANUAL,
                        UUID.randomUUID(), WORKSPACE, UUID.randomUUID(), UUID.randomUUID(), "TODO", "IN_PROGRESS",
                        UUID.randomUUID(), UUID.randomUUID(), ACTOR, Instant.now()),
                new GitPrOpenedEvent(TASK, "https://example.test/pr/2", "private/repo", ACTOR, Instant.now()),
                new GitPrMergedEvent(TASK, "https://example.test/pr/2", "private/repo", ACTOR, Instant.now()),
                new CiFailureSummarizedEvent("pipeline-2", "summary", TASK),
                new RiskDeadlineFlaggedEvent(TASK, null, "risk", RiskDeadlineFlaggedEvent.Severity.MEDIUM));
    }

    @ParameterizedTest @MethodSource("watcherEvents")
    void watchersReceiveTaskActivityAlertsAlongsideAssigneeWithoutActorOrDuplicates(DevFlowEvent event) {
        UUID watcher = UUID.randomUUID();
        UUID formerWatcher = UUID.randomUUID();
        // Watchers include: active watcher, assignee duplicate, actor (must not loop), and former member.
        when(board.findTaskWatcherIds(TASK)).thenReturn(List.of(watcher, RECIPIENT, ACTOR, formerWatcher));
        when(auth.isWorkspaceMember(watcher, WORKSPACE)).thenReturn(true);
        when(auth.isWorkspaceMember(formerWatcher, WORKSPACE)).thenReturn(false);
        if (event instanceof CiFailureSummarizedEvent || event instanceof RiskDeadlineFlaggedEvent) {
            AuthenticatedActor principal = () -> ACTOR;
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        }

        publisher.publishEvent(event);

        var ids = ArgumentCaptor.forClass(UUID.class);
        verify(service, times(1)).deliver(eq(RECIPIENT), ids.capture(), eq(WORKSPACE), eq(TASK),
                eq(event.eventType()), anyString(), anyString());
        verify(service, times(1)).deliver(eq(watcher), ids.capture(), eq(WORKSPACE), eq(TASK),
                eq(event.eventType()), anyString(), anyString());
        verify(service, never()).deliver(eq(ACTOR), any(), any(), any(), anyString(), anyString(), anyString());
        verify(service, never()).deliver(eq(formerWatcher), any(), any(), any(), anyString(), anyString(), anyString());
        assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
    }

    @Test void watcherOnUnassignedTaskStillReceivesStatusAlertAndPerRecipientFailuresAreIsolated() {
        UUID failingWatcher = UUID.randomUUID();
        UUID healthyWatcher = UUID.randomUUID();
        when(board.findTask(TASK)).thenReturn(Optional.of(new TaskSummary(TASK, WORKSPACE, "task", "TODO", null, null)));
        when(board.findTaskWatcherIds(TASK)).thenReturn(List.of(failingWatcher, healthyWatcher));
        when(auth.isWorkspaceMember(failingWatcher, WORKSPACE)).thenReturn(true);
        when(auth.isWorkspaceMember(healthyWatcher, WORKSPACE)).thenReturn(true);
        doThrow(new IllegalStateException("transient failure")).when(service)
                .deliver(eq(failingWatcher), any(), any(), any(), anyString(), anyString(), anyString());

        TaskStatusChangedEvent event = new TaskStatusChangedEvent(TASK, "Todo", "Done",
                TaskStatusChangedEvent.StatusChangeCause.MANUAL, UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                UUID.randomUUID(), "TODO", "DONE", UUID.randomUUID(), UUID.randomUUID(), ACTOR, Instant.now());

        assertThatCode(() -> publisher.publishEvent(event)).doesNotThrowAnyException();

        verify(service, times(1)).deliver(eq(healthyWatcher), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq(EventTypes.TASK_STATUS_CHANGED), anyString(), anyString());
    }

    @Test void commentNotifiesWatchersWithMentionAndAssigneePrecedenceAndExcludesActor() {
        UUID mentionedAndWatcher = UUID.randomUUID();
        UUID pureWatcher = UUID.randomUUID();
        UUID formerWatcher = UUID.randomUUID();
        when(board.findTaskWatcherIds(TASK)).thenReturn(
                List.of(mentionedAndWatcher, RECIPIENT, ACTOR, pureWatcher, formerWatcher));
        when(auth.isWorkspaceMember(mentionedAndWatcher, WORKSPACE)).thenReturn(true);
        when(auth.isWorkspaceMember(pureWatcher, WORKSPACE)).thenReturn(true);
        when(auth.isWorkspaceMember(formerWatcher, WORKSPACE)).thenReturn(false);

        TaskCommentedEvent event = commentEvent(RECIPIENT, List.of(mentionedAndWatcher));
        publisher.publishEvent(event);

        verify(service, times(1)).deliver(eq(mentionedAndWatcher), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.comment_mentioned"), anyString(), anyString());
        verify(service, never()).deliver(eq(mentionedAndWatcher), any(), any(), any(), eq("task.commented"),
                anyString(), anyString());
        verify(service, times(1)).deliver(eq(RECIPIENT), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.commented"), anyString(), anyString());
        verify(service, times(1)).deliver(eq(pureWatcher), eq(event.eventId()), eq(WORKSPACE), eq(TASK),
                eq("task.commented"), anyString(), anyString());
        verify(service, never()).deliver(eq(ACTOR), any(), any(), any(), anyString(), anyString(), anyString());
        verify(service, never()).deliver(eq(formerWatcher), any(), any(), any(), anyString(), anyString(), anyString());
    }

    @Test void watcherSubscribedSkipsSelfSubscriptionAndNotifiesCrossActorMember() {
        UUID otherWatcher = UUID.randomUUID();
        when(auth.isWorkspaceMember(otherWatcher, WORKSPACE)).thenReturn(true);

        TaskWatcherSubscribedEvent selfEvent = new TaskWatcherSubscribedEvent(
                UUID.randomUUID(), TASK, UUID.randomUUID(), WORKSPACE, ACTOR, ACTOR, UUID.randomUUID(), Instant.now());
        publisher.publishEvent(selfEvent);
        verifyNoInteractions(service);

        TaskWatcherSubscribedEvent addedByOther = new TaskWatcherSubscribedEvent(
                UUID.randomUUID(), TASK, UUID.randomUUID(), WORKSPACE, otherWatcher, ACTOR, UUID.randomUUID(), Instant.now());
        publisher.publishEvent(addedByOther);
        verify(service, times(1)).deliver(eq(otherWatcher), eq(addedByOther.eventId()), eq(WORKSPACE), eq(TASK),
                eq(EventTypes.TASK_WATCHER_SUBSCRIBED), anyString(), anyString());
    }

    @Configuration
    static class Config {
        @Bean static org.springframework.transaction.event.TransactionalEventListenerFactory eventListenerFactory() {
            return new org.springframework.transaction.event.TransactionalEventListenerFactory();
        }
        @Bean BoardApi board() { return mock(BoardApi.class); }
        @Bean AuthApi auth() { return mock(AuthApi.class); }
        @Bean NotificationService service() { return mock(NotificationService.class); }
        @Bean DataSource dataSource() { return new DriverManagerDataSource("jdbc:h2:mem:notificationEvents;DB_CLOSE_DELAY=-1", "sa", ""); }
        @Bean DataSourceTransactionManager manager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean NotificationEventListeners listener(BoardApi board, AuthApi auth, NotificationService service) {
            return new NotificationEventListeners(board, auth, service, new ObjectMapper().findAndRegisterModules(), new SimpleMeterRegistry());
        }
    }
}
