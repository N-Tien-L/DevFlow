package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.InternalCallerOperation;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardScopedOperationService;
import io.devflow.split.contract.board.BoardTransactionPhase;
import java.time.Instant;
import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FROZEN ACCEPTANCE TEST (T-085 D3 — Task 5.3).
 * Locked by SHA-256 manifest before Wave 1 dispatch. DO NOT MODIFY.
 */
class FrozenBoardAdapterAcceptanceTest {

    private static BoardScopedOperationService loadBoardService() {
        return ServiceLoader.load(BoardScopedOperationService.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "BoardScopedOperationService SPI provider must be registered in service-board"));
    }

    @Test
    void givenTwoWorkspaceMembers_whenCreatingListingAndMovingTask_thenSucceedsWithNoNetworkWaitInsideWriteTx() {
        // Given
        BoardScopedOperationService boardService = loadBoardService();
        Instant now = Instant.now();
        UUID workspaceA = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID inProgressCol = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();

        AuthDecisionResponse ownerDecision = AuthDecisionResponse.allow(
                ownerId, UUID.randomUUID(), 1, workspaceA, "board", UUID.randomUUID(),
                now, now.plusSeconds(5));
        AuthDecisionResponse memberDecision = AuthDecisionResponse.allow(
                memberId, UUID.randomUUID(), 1, workspaceA, "board", UUID.randomUUID(),
                now, now.plusSeconds(5));

        // When
        BoardActionOutcome created = boardService.createTask(
                ownerDecision, now, workspaceA, boardA, todoCol, "Gate A smoke task", List.of(memberId));
        BoardActionOutcome listed = boardService.listBoardTasks(memberDecision, now, workspaceA, boardA);
        BoardActionOutcome moved = boardService.moveTask(
                memberDecision, now, workspaceA, created.resourceId(), inProgressCol, created.version());

        // Then
        assertTrue(created.succeeded());
        assertNotNull(created.resourceId());
        assertFalse(created.networkCallInsideWriteTx(), "No network wait allowed inside @Transactional Board write");
        assertTrue(created.observedPhases().indexOf(BoardTransactionPhase.PREFLIGHT_AUTH) >= 0);
        assertTrue(created.observedPhases().indexOf(BoardTransactionPhase.PREFLIGHT_AUTH)
                < created.observedPhases().indexOf(BoardTransactionPhase.LOCAL_TX_BEGIN));

        assertTrue(listed.succeeded());

        assertTrue(moved.succeeded());
        assertTrue(moved.version() > created.version());
        assertFalse(moved.networkCallInsideWriteTx(), "No network wait allowed inside @Transactional Board move");
    }

    @Test
    void givenOutsiderFromWorkspaceB_whenAccessingWorkspaceA_thenDeniedWithIdorProtection() {
        // Given
        BoardScopedOperationService boardService = loadBoardService();
        Instant now = Instant.now();
        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();

        AuthDecisionResponse outsiderDecision = AuthDecisionResponse.allow(
                outsiderId, UUID.randomUUID(), 1, workspaceB, "board", UUID.randomUUID(),
                now, now.plusSeconds(5));

        // When
        BoardActionOutcome readAttempt = boardService.listBoardTasks(outsiderDecision, now, workspaceA, boardA);
        BoardActionOutcome createAttempt = boardService.createTask(
                outsiderDecision, now, workspaceA, boardA, todoCol, "IDOR attempt", List.of());

        // Then
        assertFalse(readAttempt.succeeded());
        assertTrue(readAttempt.httpStatus() == 403 || readAttempt.httpStatus() == 404);
        assertFalse(createAttempt.succeeded());
        assertTrue(createAttempt.httpStatus() == 403 || createAttempt.httpStatus() == 404);
        assertFalse(createAttempt.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_COMMIT));
    }

    @Test
    void givenStaleVersionOrExpiredOrUnavailableAuthDecision_whenMutating_thenConflictsOrFailsClosedBeforeWrite() {
        // Given
        BoardScopedOperationService boardService = loadBoardService();
        Instant now = Instant.now();
        UUID workspaceA = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID todoCol = UUID.randomUUID();
        UUID doneCol = UUID.randomUUID();

        AuthDecisionResponse freshDecision = AuthDecisionResponse.allow(
                UUID.randomUUID(), UUID.randomUUID(), 1, workspaceA, "board", UUID.randomUUID(),
                now, now.plusSeconds(5));
        AuthDecisionResponse expiredDecision = AuthDecisionResponse.allow(
                UUID.randomUUID(), UUID.randomUUID(), 1, workspaceA, "board", UUID.randomUUID(),
                now.minusSeconds(10), now.minusSeconds(1));
        AuthDecisionResponse authDownDecision = AuthDecisionResponse.unavailable(
                AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE, now);

        // When
        BoardActionOutcome created = boardService.createTask(
                freshDecision, now, workspaceA, boardA, todoCol, "Conflict target", List.of());
        BoardActionOutcome staleMove = boardService.moveTask(
                freshDecision, now, workspaceA, created.resourceId(), doneCol, created.version() + 99);
        BoardActionOutcome expiredWrite = boardService.createTask(
                expiredDecision, now, workspaceA, boardA, todoCol, "Expired preflight", List.of());
        BoardActionOutcome authOutageWrite = boardService.createTask(
                authDownDecision, now, workspaceA, boardA, todoCol, "Auth outage", List.of());

        // Then
        assertFalse(staleMove.succeeded());
        assertEquals(409, staleMove.httpStatus(), "Optimistic conflict must return 409 Conflict");

        assertFalse(expiredWrite.succeeded());
        assertEquals(401, expiredWrite.httpStatus());
        assertFalse(expiredWrite.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_BEGIN));

        assertFalse(authOutageWrite.succeeded());
        assertEquals(503, authOutageWrite.httpStatus());
        assertFalse(authOutageWrite.observedPhases().contains(BoardTransactionPhase.LOCAL_TX_BEGIN));
    }

    @Test
    void givenClosedBoardRoute_whenAuthorizedOwnerInvokes_thenDeniedAndAuthRemainsIndependentOfBoard() {
        // Given
        BoardScopedOperationService boardService = loadBoardService();
        Instant now = Instant.now();
        UUID workspaceA = UUID.randomUUID();
        AuthDecisionResponse ownerDecision = AuthDecisionResponse.allow(
                UUID.randomUUID(), UUID.randomUUID(), 1, workspaceA, "board", UUID.randomUUID(),
                now, now.plusSeconds(5));

        // When
        BoardActionOutcome deleteTask = boardService.attemptClosedOperation(
                ownerDecision, now, "DELETE", "/api/v1/tasks/" + UUID.randomUUID());
        BoardActionOutcome bulkAction = boardService.attemptClosedOperation(
                ownerDecision, now, "POST", "/api/v1/boards/" + UUID.randomUUID() + "/bulk-actions");

        // Then
        assertFalse(deleteTask.succeeded());
        assertTrue(deleteTask.httpStatus() == 403 || deleteTask.httpStatus() == 404);
        assertFalse(bulkAction.succeeded());
        assertTrue(bulkAction.httpStatus() == 403 || bulkAction.httpStatus() == 404);
        assertFalse(InternalCallerOperation.BOARD_FIND_BOARD.isPermittedCaller("auth"),
                "Auth must remain strictly independent of Board in split mode");
    }
}
