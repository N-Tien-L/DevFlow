package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardProgressResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Verifies {@link BoardExportService} resolves assignees and renders CSV/PDF strictly outside the
 * read-only database transaction (T-050 virtual-thread / connection-pool safety).
 */
class BoardExportServiceTransactionBoundaryTest {

    @Test
    @SuppressWarnings("unchecked")
    void resolvesAssigneesAndRendersExportStrictlyOutsideDatabaseTransaction() {
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID assigneeId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-13T10:00:00Z");

        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AuthenticatedActorProvider actorProvider = mock(AuthenticatedActorProvider.class);
        WorkspaceMembershipPermissionService permissionService = mock(WorkspaceMembershipPermissionService.class);
        BoardAnalyticsRateLimiter rateLimiter = new BoardAnalyticsRateLimiter(10, 60);
        BoardAnalyticsService analyticsService = mock(BoardAnalyticsService.class);
        AuthApi authApi = mock(AuthApi.class);
        BoardCsvExporter csvExporter = mock(BoardCsvExporter.class);
        BoardPdfExporter pdfExporter = mock(BoardPdfExporter.class);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(meterRegistry);
        BoardCustomFieldAndExportMetrics metrics = new BoardCustomFieldAndExportMetrics(provider);

        PlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                TransactionSynchronizationManager.setActualTransactionActive(true);
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        };

        when(actorProvider.requireUserId()).thenReturn(actorId);
        when(permissionService.isMember(actorId, workspaceId)).thenReturn(true);

        // Stub board lookup, custom fields, labels, and tasks via NamedParameterJdbcTemplate -> JdbcTemplate.
        // We verify using a lightweight subclass that bypasses SQL execution while exercising readTx + outside-TX boundary.
        AtomicBoolean txActiveDuringRender = new AtomicBoolean(true);
        AtomicBoolean txActiveDuringAuthBatch = new AtomicBoolean(true);

        when(analyticsService.computeBoardProgressSnapshot(eq(boardId), eq(workspaceId), eq("Tx Board"), eq(14)))
                .thenAnswer(invocation -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                    return new BoardProgressResponse(boardId, workspaceId, now, 14, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                            List.of(), List.of(), List.of());
                });

        when(authApi.findUsers(any())).thenAnswer(invocation -> {
            txActiveDuringAuthBatch.set(TransactionSynchronizationManager.isActualTransactionActive());
            return Map.of(assigneeId, new UserSummary(assigneeId, "dev@devflow.vn", "Dev User"));
        });
        when(csvExporter.render(any(), any())).thenAnswer(invocation -> {
            txActiveDuringRender.set(TransactionSynchronizationManager.isActualTransactionActive());
            return "ok".getBytes(StandardCharsets.UTF_8);
        });

        // Stub JdbcTemplate calls from NamedParameterJdbcTemplate:
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    PreparedStatementCreator psc = invocation.getArgument(0);
                    String sql = psc instanceof SqlProvider sp ? sp.getSql() : "";
                    RowMapper<?> mapper = invocation.getArgument(1);
                    if (sql != null && sql.contains("FROM boards")) {
                        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                        when(rs.getObject("id", UUID.class)).thenReturn(boardId);
                        when(rs.getObject("workspace_id", UUID.class)).thenReturn(workspaceId);
                        when(rs.getString("name")).thenReturn("Tx Board");
                        when(rs.getBoolean("is_archived")).thenReturn(false);
                        return List.of(mapper.mapRow(rs, 0));
                    }
                    if (sql != null && sql.contains("FROM tasks t")) {
                        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                        when(rs.getObject("id", UUID.class)).thenReturn(taskId);
                        when(rs.getObject("task_number")).thenReturn(76);
                        when(rs.getString("title")).thenReturn("Export Task");
                        when(rs.getString("column_name")).thenReturn("In Progress");
                        when(rs.getString("status_category")).thenReturn("IN_PROGRESS");
                        when(rs.getString("priority")).thenReturn("HIGH");
                        when(rs.getString("issue_type")).thenReturn("FEATURE");
                        when(rs.getObject("story_points")).thenReturn(3);
                        when(rs.getObject("assignee_id", UUID.class)).thenReturn(assigneeId);
                        when(rs.getTimestamp("due_date")).thenReturn(null);
                        when(rs.getBoolean("is_archived")).thenReturn(false);
                        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(now));
                        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(now));
                        return List.of(mapper.mapRow(rs, 0));
                    }
                    return List.of();
                });

        BoardExportService service = new BoardExportService(
                jdbcTemplate, actorProvider, permissionService, rateLimiter, analyticsService,
                authApi, csvExporter, pdfExporter, metrics, txManager, Clock.fixed(now, ZoneOffset.UTC));

        BoardExportService.ExportedDocument exported = service.exportCsv(boardId, 14, false);

        assertThat(exported.filename()).isEqualTo("board-tx-board.csv");
        assertThat(txActiveDuringAuthBatch.get()).isFalse();
        assertThat(txActiveDuringRender.get()).isFalse();
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        verify(authApi).findUsers(Set.of(assigneeId));
        verify(csvExporter).render(any(), anyMap());
    }
}
