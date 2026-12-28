package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.devflow.notification.internal.NotificationPreflight.Need;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NotificationOwnerFactsTest {
    private final UUID user = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID active = UUID.randomUUID();
    private final UUID archived = UUID.randomUUID();
    private final NotificationOwnerAnswers owners = mock(NotificationOwnerAnswers.class);
    private final NotificationOwnerFacts facts = new NotificationOwnerFacts(owners);

    @BeforeEach
    void answers() {
        when(owners.withDeadline()).thenReturn(owners);
        when(owners.activeMembers(workspace, Set.of(user))).thenReturn(Set.of(user));
        when(owners.activeTaskBoards(eq(workspace), any())).thenReturn(Map.of(active, board));
    }

    @Test
    void aDecisionIsAnsweredFromOneDeadlineOverAllPages() {
        boolean decided = facts.decide(() -> Optional.of(need()), () -> {
            assertThat(facts.covers(user)).isTrue();
            assertThat(facts.covers(UUID.randomUUID())).isFalse();
            assertThat(facts.isMember(user, workspace)).isTrue();
            assertThat(facts.tasks(Set.of(active, archived))).containsOnlyKeys(active);
            assertThat(facts.task(active).orElseThrow().boardId()).isEqualTo(board);
            assertThat(facts.task(archived)).isEmpty();
            return true;
        });
        assertThat(decided).isTrue();
        verify(owners, times(1)).withDeadline();
        verify(owners).activeTaskBoards(workspace, Set.of(active, archived));
    }

    @Test
    void aQuestionThatWasNotAskedBeforeIsRefused() {
        facts.decide(() -> Optional.of(need()), () -> {
            for (Runnable question : List.<Runnable>of(() -> facts.task(UUID.randomUUID()),
                    () -> facts.tasks(Set.of(active, UUID.randomUUID())),
                    () -> facts.isMember(user, UUID.randomUUID()),
                    () -> facts.isMember(UUID.randomUUID(), workspace))) {
                assertThatThrownBy(question::run).isInstanceOf(NotificationOwnerFacts.Unprepared.class);
            }
            return null;
        });
        // Nothing is left for the next decision on this thread, also when one fails.
        assertThatThrownBy(() -> facts.decide(() -> Optional.of(need()), () -> {
            throw new IllegalArgumentException("fixture");
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(facts.covers(user)).isFalse();
        assertThatThrownBy(() -> facts.task(active)).isInstanceOf(NotificationOwnerFacts.Unprepared.class);
    }

    @Test
    void aFailedAnswerStopsTheDecision() {
        when(owners.activeTaskBoards(eq(workspace), any())).thenThrow(new NotificationOwnerAnswers.Unavailable("down"));
        assertThatThrownBy(() -> facts.decide(() -> Optional.of(need()), () -> {
            throw new AssertionError("must not decide");
        })).isInstanceOf(NotificationOwnerAnswers.Unavailable.class);
    }

    private Need need() {
        var first = item(active);
        return new Need(user, after -> after == null ? List.of(first)
                : after.equals(first) ? List.of(item(archived)) : List.of());
    }

    private Intent item(UUID task) {
        return new Intent(UUID.randomUUID(), user, workspace, board, task, Category.MENTION, EmailMode.DAILY,
                Instant.EPOCH, Instant.EPOCH, UUID.randomUUID());
    }
}
