package io.devflow.split.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardTransactionPhase;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SplitBoardOperationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-25T12:00:00Z");

    @Test
    void twoMemberCreateListMoveRecordsPhasesAndIncrementsVersion() {
        InMemoryBoardStore store = new InMemoryBoardStore();
        SplitBoardOperationService service = new SplitBoardOperationService(
                store, new io.devflow.split.route.DefaultRestrictedRoutePolicy());

        UUID workspaceA = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID inProgressCol = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();

        AuthDecisionResponse owner = allow(workspaceA, ownerId, "board", NOW.plusSeconds(5));
        AuthDecisionResponse member = allow(workspaceA, memberId, "gateway", NOW.plusSeconds(5));

        BoardActionOutcome created = service.createTask(
                owner, NOW, workspaceA, boardA, todoCol, "  Wire split adapters  ", List.of(memberId, ownerId, memberId));
        assertTrue(created.succeeded());
        assertEquals(201, created.httpStatus());
        assertEquals(1L, created.version());
        assertFalse(created.networkCallInsideWriteTx());
        assertEquals(List.of(
                BoardTransactionPhase.PREFLIGHT_AUTH,
                BoardTransactionPhase.LOCAL_TX_BEGIN,
                BoardTransactionPhase.LOCAL_TX_COMMIT), created.observedPhases());

        BoardActionOutcome listed = service.listBoardTasks(member, NOW, workspaceA, boardA);
        assertTrue(listed.succeeded());
        assertEquals(200, listed.httpStatus());
        assertEquals(List.of(BoardTransactionPhase.PREFLIGHT_AUTH), listed.observedPhases());

        List<BoardTaskRecord> tasks = store.fetchBoardTasks(workspaceA, boardA);
        assertEquals(1, tasks.size());
        assertEquals("Wire split adapters", tasks.get(0).title());
        assertEquals(List.of(memberId, ownerId), tasks.get(0).assigneeIds());

        BoardActionOutcome moved = service.moveTask(
                member, NOW, workspaceA, created.resourceId(), inProgressCol, created.version());
        assertTrue(moved.succeeded());
        assertEquals(200, moved.httpStatus());
        assertEquals(2L, moved.version());
        assertFalse(moved.networkCallInsideWriteTx());
        assertEquals(List.of(
                BoardTransactionPhase.PREFLIGHT_AUTH,
                BoardTransactionPhase.LOCAL_TX_BEGIN,
                BoardTransactionPhase.LOCAL_TX_COMMIT), moved.observedPhases());
    }

    @Test
    void optimisticConflictRollsBackWithoutMutatingTask() {
        InMemoryBoardStore store = new InMemoryBoardStore();
        SplitBoardOperationService service = new SplitBoardOperationService(
                store, new io.devflow.split.route.DefaultRestrictedRoutePolicy());

        UUID workspaceA = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID doneCol = UUID.randomUUID();
        AuthDecisionResponse owner = allow(workspaceA, UUID.randomUUID(), "board", NOW.plusSeconds(5));

        BoardActionOutcome created = service.createTask(
                owner, NOW, workspaceA, boardA, todoCol, "Target task", List.of());
        BoardActionOutcome conflict = service.moveTask(
                owner, NOW, workspaceA, created.resourceId(), doneCol, created.version() + 10);

        assertFalse(conflict.succeeded());
        assertEquals(409, conflict.httpStatus());
        assertEquals(BoardSplitJdbcStore.CODE_OPTIMISTIC_CONFLICT, conflict.problemCode());
        assertEquals(1L, conflict.version());
        assertEquals(List.of(
                BoardTransactionPhase.PREFLIGHT_AUTH,
                BoardTransactionPhase.LOCAL_TX_BEGIN,
                BoardTransactionPhase.LOCAL_TX_ROLLBACK), conflict.observedPhases());

        BoardTaskRecord stored = store.fetchBoardTasks(workspaceA, boardA).get(0);
        assertEquals(todoCol, stored.columnId());
        assertEquals(1L, stored.version());
    }

    @Test
    void outsiderIdorDeniedOnReadCreateAndMoveWithZeroWrites() {
        InMemoryBoardStore store = new InMemoryBoardStore();
        SplitBoardOperationService service = new SplitBoardOperationService(
                store, new io.devflow.split.route.DefaultRestrictedRoutePolicy());

        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID doneCol = UUID.randomUUID();

        AuthDecisionResponse ownerA = allow(workspaceA, UUID.randomUUID(), "board", NOW.plusSeconds(5));
        AuthDecisionResponse outsiderB = allow(workspaceB, UUID.randomUUID(), "board", NOW.plusSeconds(5));

        BoardActionOutcome created = service.createTask(
                ownerA, NOW, workspaceA, boardA, todoCol, "Owner task", List.of());
        assertNotNull(created.resourceId());

        BoardActionOutcome readDenied = service.listBoardTasks(outsiderB, NOW, workspaceA, boardA);
        BoardActionOutcome createDenied = service.createTask(
                outsiderB, NOW, workspaceA, boardA, todoCol, "Forged task", List.of());
        BoardActionOutcome moveDenied = service.moveTask(
                outsiderB, NOW, workspaceA, created.resourceId(), doneCol, created.version());

        assertEquals(403, readDenied.httpStatus());
        assertEquals(403, createDenied.httpStatus());
        assertEquals(403, moveDenied.httpStatus());
        assertFalse(createDenied.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_BEGIN));
        assertFalse(moveDenied.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_BEGIN));
        assertEquals(1, store.fetchBoardTasks(workspaceA, boardA).size());
        assertEquals(todoCol, store.fetchBoardTasks(workspaceA, boardA).get(0).columnId());
    }

    @Test
    void nullUnavailableExpiredDeniedAndWrongCallerRefusedBeforeWriteTx() {
        SplitBoardOperationService service = new SplitBoardOperationService();
        UUID workspaceA = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();

        AuthDecisionResponse unavailable = AuthDecisionResponse.unavailable(
                AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE, NOW);
        AuthDecisionResponse expired = allow(workspaceA, UUID.randomUUID(), "board", NOW.minusSeconds(1));
        AuthDecisionResponse revoked = AuthDecisionResponse.deny(
                AuthDecisionStatus.DENY_REVOKED, 401, AuthDecisionResponse.CODE_SESSION_REVOKED, NOW);
        AuthDecisionResponse wrongCaller = allow(workspaceA, UUID.randomUUID(), "auth", NOW.plusSeconds(5));

        BoardActionOutcome nullOutcome = service.createTask(
                null, NOW, workspaceA, boardA, todoCol, "Null auth", List.of());
        BoardActionOutcome unavailableOutcome = service.createTask(
                unavailable, NOW, workspaceA, boardA, todoCol, "Down auth", List.of());
        BoardActionOutcome expiredOutcome = service.createTask(
                expired, NOW, workspaceA, boardA, todoCol, "Expired auth", List.of());
        BoardActionOutcome revokedOutcome = service.createTask(
                revoked, NOW, workspaceA, boardA, todoCol, "Revoked auth", List.of());
        BoardActionOutcome wrongCallerOutcome = service.createTask(
                wrongCaller, NOW, workspaceA, boardA, todoCol, "Wrong caller", List.of());

        assertEquals(503, nullOutcome.httpStatus());
        assertEquals(503, unavailableOutcome.httpStatus());
        assertEquals(401, expiredOutcome.httpStatus());
        assertEquals(401, revokedOutcome.httpStatus());
        assertEquals(403, wrongCallerOutcome.httpStatus());

        for (BoardActionOutcome outcome : List.of(
                nullOutcome, unavailableOutcome, expiredOutcome, revokedOutcome, wrongCallerOutcome)) {
            assertFalse(outcome.succeeded());
            assertFalse(outcome.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_BEGIN));
        }
    }

    @Test
    void closedBoardRoutesDeniedForAuthorizedOwnerAndAuthRemainsIndependent() {
        SplitBoardOperationService service = new SplitBoardOperationService();
        UUID workspaceA = UUID.randomUUID();
        AuthDecisionResponse owner = allow(workspaceA, UUID.randomUUID(), "board", NOW.plusSeconds(5));

        BoardActionOutcome deleteTask = service.attemptClosedOperation(
                owner, NOW, "DELETE", "/api/v1/tasks/" + UUID.randomUUID());
        BoardActionOutcome deleteBoard = service.attemptClosedOperation(
                owner, NOW, "DELETE", "/api/v1/boards/" + UUID.randomUUID());
        BoardActionOutcome bulkActions = service.attemptClosedOperation(
                owner, NOW, "POST", "/api/v1/boards/" + UUID.randomUUID() + "/bulk-actions");

        assertFalse(deleteTask.succeeded());
        assertEquals(403, deleteTask.httpStatus());
        assertFalse(deleteBoard.succeeded());
        assertEquals(403, deleteBoard.httpStatus());
        assertFalse(bulkActions.succeeded());
        assertEquals(403, bulkActions.httpStatus());

        assertFalse(InternalCallerOperation.BOARD_FIND_BOARD.isPermittedCaller("auth"));
        assertFalse(InternalCallerOperation.BOARD_FIND_TASK.isPermittedCaller("auth"));
    }

    private static AuthDecisionResponse allow(UUID workspaceId, UUID userId, String caller, Instant expiresAt) {
        return AuthDecisionResponse.allow(
                userId, UUID.randomUUID(), 1, workspaceId, caller, UUID.randomUUID(), NOW, expiresAt);
    }
}
