package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardTransactionPhase;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class BoardSplitJdbcStoreTest {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;

    private BoardSplitJdbcStore store;
    private AuthApi authApi;
    private SplitBoardOperationService service;
    private UUID workspaceA;
    private UUID workspaceB;
    private UUID boardA;
    private UUID todoCol;
    private UUID inProgressCol;

    @BeforeAll
    static void startDatabase() {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Flyway.configure().dataSource(dataSource).schemas("history").defaultSchema("public").load().migrate();
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @BeforeEach
    void setUp() {
        authApi = mock(AuthApi.class);
        store = new BoardSplitJdbcStore(dataSource, authApi);
        service = new SplitBoardOperationService(store, new DefaultRestrictedRoutePolicy());
        workspaceA = UUID.randomUUID();
        workspaceB = UUID.randomUUID();
        boardA = UUID.randomUUID();
        todoCol = UUID.randomUUID();
        inProgressCol = UUID.randomUUID();

        store.createBoard(boardA, workspaceA, "Gate A Board");
        store.createColumn(todoCol, boardA, "Todo", 0, "TODO");
        store.createColumn(inProgressCol, boardA, "In Progress", 1, "IN_PROGRESS");
    }

    @Test
    void twoMemberCreateListMovePersistsInPostgresWithTaskKeyCounterAndOrderedAssignees() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        when(authApi.isWorkspaceMember(ownerId, workspaceA)).thenReturn(true);
        when(authApi.isWorkspaceMember(memberId, workspaceA)).thenReturn(true);
        AuthDecisionResponse owner = allow(workspaceA, ownerId);
        AuthDecisionResponse member = allow(workspaceA, memberId);

        BoardActionOutcome rejected = service.createTask(
                owner, NOW, workspaceA, boardA, todoCol, "Invalid assignee", List.of(UUID.randomUUID()));
        assertEquals(BoardSplitJdbcStore.CODE_ASSIGNEE_NOT_MEMBER, rejected.problemCode());
        assertEquals(0, store.countTasksInBoard(boardA));
        assertEquals(List.of(BoardTransactionPhase.PREFLIGHT_AUTH), rejected.observedPhases());

        BoardActionOutcome created = service.createTask(
                owner, NOW, workspaceA, boardA, todoCol, "JDBC split task", List.of(memberId, ownerId, memberId));
        assertTrue(created.succeeded());
        assertEquals(201, created.httpStatus());
        assertEquals(1L, created.version());
        assertFalse(created.networkCallInsideWriteTx());
        assertEquals(List.of(
                BoardTransactionPhase.PREFLIGHT_AUTH,
                BoardTransactionPhase.LOCAL_TX_BEGIN,
                BoardTransactionPhase.LOCAL_TX_COMMIT), created.observedPhases());
        assertEquals(1, store.currentWorkspaceTaskKeyCounter(workspaceA));

        BoardActionOutcome listed = service.listBoardTasks(member, NOW, workspaceA, boardA);
        assertTrue(listed.succeeded());

        Optional<List<BoardTaskRecord>> fetched = store.fetchBoardTasks(workspaceA, boardA);
        assertTrue(fetched.isPresent());
        assertEquals(1, fetched.get().size());
        BoardTaskRecord task = fetched.get().get(0);
        assertEquals(List.of(memberId, ownerId), task.assigneeIds());
        assertEquals(1, task.taskNumber());
        assertEquals(1L, task.version());

        BoardActionOutcome moved = service.moveTask(
                member, NOW, workspaceA, created.resourceId(), inProgressCol, created.version());
        assertTrue(moved.succeeded());
        assertEquals(200, moved.httpStatus());
        assertEquals(2L, moved.version());
        assertFalse(moved.networkCallInsideWriteTx());

        BoardTaskRecord afterMove = store.fetchBoardTasks(workspaceA, boardA).orElseThrow().get(0);
        assertEquals(inProgressCol, afterMove.columnId());
        assertEquals(2L, afterMove.version());
    }

    @Test
    void optimisticConflictRollsBackPostgresWriteWithoutMutatingRow() {
        AuthDecisionResponse owner = allow(workspaceA, UUID.randomUUID());
        BoardActionOutcome created = service.createTask(
                owner, NOW, workspaceA, boardA, todoCol, "Conflict row", List.of());

        BoardActionOutcome stale = service.moveTask(
                owner, NOW, workspaceA, created.resourceId(), inProgressCol, created.version() + 99);
        assertFalse(stale.succeeded());
        assertEquals(409, stale.httpStatus());
        assertEquals(BoardSplitJdbcStore.CODE_OPTIMISTIC_CONFLICT, stale.problemCode());
        assertEquals(List.of(
                BoardTransactionPhase.PREFLIGHT_AUTH,
                BoardTransactionPhase.LOCAL_TX_BEGIN,
                BoardTransactionPhase.LOCAL_TX_ROLLBACK), stale.observedPhases());

        BoardTaskRecord stored = store.fetchBoardTasks(workspaceA, boardA).orElseThrow().get(0);
        assertEquals(todoCol, stored.columnId());
        assertEquals(1L, stored.version());
    }

    @Test
    void outsiderIdorDeniedWithZeroDbWritesAndCrossWorkspaceStoreLookupMasked() {
        AuthDecisionResponse ownerA = allow(workspaceA, UUID.randomUUID());
        AuthDecisionResponse outsiderB = allow(workspaceB, UUID.randomUUID());

        BoardActionOutcome readDenied = service.listBoardTasks(outsiderB, NOW, workspaceA, boardA);
        BoardActionOutcome createDenied = service.createTask(
                outsiderB, NOW, workspaceA, boardA, todoCol, "IDOR JDBC attempt", List.of());
        assertEquals(403, readDenied.httpStatus());
        assertEquals(403, createDenied.httpStatus());
        assertEquals(0, store.countTasksInBoard(boardA));

        BoardActionOutcome created = service.createTask(
                ownerA, NOW, workspaceA, boardA, todoCol, "Scoped task", List.of());
        assertTrue(store.fetchBoardTasks(workspaceB, boardA).isEmpty());
        BoardActionOutcome directMoveDenied = store.moveTask(
                workspaceB, created.resourceId(), inProgressCol, 1L, new java.util.ArrayList<>());
        assertFalse(directMoveDenied.succeeded());
        assertEquals(404, directMoveDenied.httpStatus());
        assertEquals(1, store.countTasksInBoard(boardA));
        assertEquals(todoCol, store.fetchBoardTasks(workspaceA, boardA).orElseThrow().get(0).columnId());
    }

    @Test
    void scopedAuthHttpAdapterThrowsImmediatelyInsideRealJdbcWriteTransaction() {
        ScopedAuthHttpAdapter authAdapter = new ScopedAuthHttpAdapter(
                URI.create("http://127.0.0.1:1"), 200, 1000, Clock.fixed(NOW, ZoneOffset.UTC), () -> "jdbc-tx");
        UUID userId = UUID.randomUUID();

        assertThrows(IllegalStateException.class, () -> store.runInsideWriteTransaction(() -> {
            assertTrue(WriteTransactionNetworkGuard.isWriteTransactionActive());
            authAdapter.isWorkspaceMember(userId, workspaceA);
        }));
        assertFalse(WriteTransactionNetworkGuard.isWriteTransactionActive());
    }

    private static AuthDecisionResponse allow(UUID workspaceId, UUID userId) {
        return AuthDecisionResponse.allow(
                userId, UUID.randomUUID(), 1, workspaceId, "board", UUID.randomUUID(), NOW, NOW.plusSeconds(5));
    }
}
