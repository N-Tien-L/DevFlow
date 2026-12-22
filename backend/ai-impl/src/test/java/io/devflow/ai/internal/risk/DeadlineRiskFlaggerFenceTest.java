package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.AiWorkspaceWriteDeniedException;
import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** T-064: {@link DeadlineRiskFlagger} takes the Pattern C fence inside its flag transaction before any upsert. */
class DeadlineRiskFlaggerFenceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:15:00Z");
    private static final UUID WORKSPACE = UUID.randomUUID();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final List<RiskDeadlineFlaggedEvent> flagged = new ArrayList<>();
    private final List<WorkspaceWriteAccessRequestedEvent> requests = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
    }

    private DeadlineRiskFlagger flagger(java.util.function.Consumer<WorkspaceWriteAccessRequestedEvent> decision) {
        ApplicationEventPublisher events = event -> {
            if (event instanceof WorkspaceWriteAccessRequestedEvent request) {
                requests.add(request);
                decision.accept(request);
            } else if (event instanceof RiskDeadlineFlaggedEvent flag) {
                flagged.add(flag);
            }
        };
        var beans = new StaticListableBeanFactory(java.util.Map.of("clock", Clock.fixed(NOW, ZoneOffset.UTC)));
        return new DeadlineRiskFlagger(jdbc, events, new AiWorkspaceWriteFence(events),
                beans.getBeanProvider(Clock.class), transactionManager);
    }

    private static TaskDeadlineCandidate candidate() {
        return new TaskDeadlineCandidate(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                NOW.plusSeconds(3600), ColumnStatusCategory.TODO);
    }

    private static DeadlineRiskRules.Assessment assessment() {
        return new DeadlineRiskRules.Assessment(Severity.HIGH, RiskReason.OVERDUE, "Overdue by 1 hour");
    }

    @Test
    void grantedDecisionAllowsTheFlagUpsertAndPublishes() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        DeadlineRiskFlagger flagger = flagger(request -> request.recordDecision(true));

        assertThat(flagger.flag(candidate(), assessment())).isTrue();

        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().workspaceId()).isEqualTo(WORKSPACE);
        assertThat(requests.getFirst().isGranted()).isTrue();
        verify(jdbc).update(anyString(), any(Object[].class));
        assertThat(flagged).hasSize(1);
    }

    @Test
    void deniedDecisionRejectsTheFlagBeforeAnyUpsert() {
        DeadlineRiskFlagger flagger = flagger(request -> request.recordDecision(false));

        assertThatThrownBy(() -> flagger.flag(candidate(), assessment()))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(requests).hasSize(1);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        assertThat(flagged).isEmpty();
    }

    @Test
    void pendingDecisionRejectsTheFlagBeforeAnyUpsert() {
        DeadlineRiskFlagger flagger = flagger(request -> { });

        assertThatThrownBy(() -> flagger.flag(candidate(), assessment()))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(requests).hasSize(1);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        assertThat(flagged).isEmpty();
    }

    @Test
    void ambiguousDecisionRejectsTheFlagBeforeAnyUpsert() {
        DeadlineRiskFlagger flagger = flagger(request -> {
            request.recordDecision(true);
            request.recordDecision(true);
        });

        assertThatThrownBy(() -> flagger.flag(candidate(), assessment()))
                .isInstanceOf(AiWorkspaceWriteDeniedException.class);

        assertThat(requests).hasSize(1);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        assertThat(flagged).isEmpty();
    }
}
