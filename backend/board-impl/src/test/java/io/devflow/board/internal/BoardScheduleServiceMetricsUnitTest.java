package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.board.internal.repository.TaskLinkRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionTimedOutException;

class BoardScheduleServiceMetricsUnitTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<MeterRegistry> providerFor(MeterRegistry registry) {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(registry);
        return provider;
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsTimeoutOutcomeOnQueryAndTransactionTimeouts() {
        UUID actorId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();

        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        WorkspaceMembershipPermissionService permissionService = mock(WorkspaceMembershipPermissionService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        when(actorProvider.requireUserId()).thenReturn(actorId);
        // First query resolves board workspaceId; subsequent transaction fails with timeout.
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(RowMapper.class)))
                .thenReturn(List.of(workspaceId));
        when(permissionService.isMember(actorId, workspaceId)).thenReturn(true);
        when(txManager.getTransaction(any()))
                .thenThrow(new TransactionTimedOutException("tx timed out"))
                .thenThrow(new QueryTimeoutException("query timed out"));

        BoardScheduleService service = new BoardScheduleService(
                jdbcTemplate,
                actorProvider,
                permissionService,
                new BoardAnalyticsRateLimiter(120, 60),
                mock(TaskLabelReader.class),
                mock(TaskLinkRepository.class),
                providerFor(registry),
                txManager,
                Clock.fixed(Instant.parse("2026-12-13T09:00:00Z"), ZoneOffset.UTC));

        assertThatThrownBy(() -> service.getSchedule(boardId, "2026-12-01", "2026-12-31"))
                .isInstanceOf(TransactionTimedOutException.class);
        assertThatThrownBy(() -> service.getSchedule(boardId, "2026-12-01", "2026-12-31"))
                .isInstanceOf(QueryTimeoutException.class);

        assertThat(registry.counter("devflow.board.schedule.requests", "outcome", "timeout").count())
                .isEqualTo(2.0);
        assertThat(registry.find("devflow.board.schedule.requests").tag("outcome", "success").counter())
                .isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsErrorOutcomeOnUnexpectedRuntimeFailure() {
        UUID actorId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();

        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        when(actorProvider.requireUserId()).thenReturn(actorId);
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(RowMapper.class)))
                .thenThrow(new IllegalStateException("unexpected driver failure"));

        BoardScheduleService service = new BoardScheduleService(
                jdbcTemplate,
                actorProvider,
                mock(WorkspaceMembershipPermissionService.class),
                new BoardAnalyticsRateLimiter(120, 60),
                mock(TaskLabelReader.class),
                mock(TaskLinkRepository.class),
                providerFor(registry),
                txManager,
                Clock.fixed(Instant.parse("2026-12-13T09:00:00Z"), ZoneOffset.UTC));

        assertThatThrownBy(() -> service.getSchedule(boardId, "2026-12-01", "2026-12-31"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(registry.counter("devflow.board.schedule.requests", "outcome", "error").count())
                .isEqualTo(1.0);
        assertThat(registry.find("devflow.board.schedule.requests").tag("outcome", "success").counter())
                .isNull();
    }
}
