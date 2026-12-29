package io.devflow.split.board;

import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.board.BoardScopedOperationService;
import io.devflow.split.contract.board.BoardTransactionPhase;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.RouteDecision;
import io.devflow.split.contract.route.RouteMatchRequest;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;

/**
 * Default {@link BoardScopedOperationService} SPI provider for {@code service-board}.
 *
 * <p>Enforces preflight Auth validation strictly before opening any local Board write transaction,
 * workspace-scoped IDOR protection, caller binding validation, optimistic concurrency conflict
 * rollback (409), closed route denial via {@link RestrictedRoutePolicy}, and zero synchronous
 * network calls inside active write transactions.
 */
public final class SplitBoardOperationService implements BoardScopedOperationService {

    private static final Set<String> PERMITTED_CALLERS = Set.of("board", "gateway");
    private static final String CODE_INVALID_REQUEST = "INVALID_REQUEST";

    private final BoardOperationStore store;
    private final RestrictedRoutePolicy routePolicy;

    public SplitBoardOperationService() {
        this(new InMemoryBoardStore(), loadRoutePolicy());
    }

    public SplitBoardOperationService(BoardOperationStore store, RestrictedRoutePolicy routePolicy) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.routePolicy = Objects.requireNonNull(routePolicy, "routePolicy must not be null");
    }

    @Override
    public BoardActionOutcome createTask(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID boardId,
            UUID columnId,
            String title,
            List<UUID> assigneeIds
    ) {
        List<BoardTransactionPhase> phases = new ArrayList<>();
        BoardActionOutcome rejected = validatePreflight(preflightDecision, now, workspaceId, true, phases);
        if (rejected != null) {
            return rejected;
        }
        if (boardId == null || columnId == null || title == null || title.isBlank()) {
            return new BoardActionOutcome(false, 400, CODE_INVALID_REQUEST, null, 0L, phases, false);
        }
        return store.createTask(workspaceId, boardId, columnId, title.trim(), assigneeIds, phases);
    }

    @Override
    public BoardActionOutcome listBoardTasks(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID boardId
    ) {
        List<BoardTransactionPhase> phases = new ArrayList<>();
        BoardActionOutcome rejected = validatePreflight(preflightDecision, now, workspaceId, true, phases);
        if (rejected != null) {
            return rejected;
        }
        if (boardId == null) {
            return new BoardActionOutcome(false, 400, CODE_INVALID_REQUEST, null, 0L, phases, false);
        }
        return store.listBoardTasks(workspaceId, boardId, phases);
    }

    @Override
    public BoardActionOutcome moveTask(
            AuthDecisionResponse preflightDecision,
            Instant now,
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion
    ) {
        List<BoardTransactionPhase> phases = new ArrayList<>();
        BoardActionOutcome rejected = validatePreflight(preflightDecision, now, workspaceId, true, phases);
        if (rejected != null) {
            return rejected;
        }
        if (taskId == null || targetColumnId == null || expectedVersion < 0L) {
            return new BoardActionOutcome(false, 400, CODE_INVALID_REQUEST, null, 0L, phases, false);
        }
        return store.moveTask(workspaceId, taskId, targetColumnId, expectedVersion, phases);
    }

    @Override
    public BoardActionOutcome attemptClosedOperation(
            AuthDecisionResponse preflightDecision,
            Instant now,
            String method,
            String path
    ) {
        List<BoardTransactionPhase> phases = new ArrayList<>();
        BoardActionOutcome rejected = validatePreflight(preflightDecision, now, null, false, phases);
        if (rejected != null) {
            return rejected;
        }
        if (method == null || method.isBlank() || path == null || path.isBlank()) {
            return new BoardActionOutcome(false, 400, CODE_INVALID_REQUEST, null, 0L, phases, false);
        }
        RouteDecision decision = routePolicy.evaluate(
                RouteMatchRequest.directToOwner(ServiceOwner.BOARD, method, path, Map.of()));
        if (!decision.allowed()) {
            return new BoardActionOutcome(
                    false, decision.httpStatus(), decision.problemCode(), null, 0L, phases, false);
        }
        return new BoardActionOutcome(
                false, 403, RouteDecision.CODE_ROUTE_CLOSED, null, 0L, phases, false);
    }

    private static BoardActionOutcome validatePreflight(
            AuthDecisionResponse decision,
            Instant now,
            UUID workspaceId,
            boolean requireWorkspaceScope,
            List<BoardTransactionPhase> phases
    ) {
        phases.add(BoardTransactionPhase.PREFLIGHT_AUTH);

        if (decision == null || now == null
                || decision.status() == AuthDecisionStatus.UNAVAILABLE_DEPENDENCY) {
            return new BoardActionOutcome(
                    false, 503, AuthDecisionResponse.CODE_DEPENDENCY_UNAVAILABLE, null, 0L, phases, false);
        }

        if (!decision.isAllowedAndFresh(now)) {
            String code = decision.problemCode() != null && !decision.problemCode().isBlank()
                    ? decision.problemCode()
                    : AuthDecisionResponse.CODE_UNAUTHORIZED;
            return new BoardActionOutcome(false, 401, code, null, 0L, phases, false);
        }

        String caller = decision.boundCallerService();
        if (caller == null || !PERMITTED_CALLERS.contains(caller) || decision.boundAssertionId() == null) {
            return new BoardActionOutcome(
                    false, 403, AuthDecisionResponse.CODE_FORBIDDEN, null, 0L, phases, false);
        }

        if (requireWorkspaceScope
                && (workspaceId == null || decision.workspaceId() == null
                || !decision.workspaceId().equals(workspaceId))) {
            return new BoardActionOutcome(
                    false, 403, AuthDecisionResponse.CODE_FORBIDDEN, null, 0L, phases, false);
        }

        return null;
    }

    private static RestrictedRoutePolicy loadRoutePolicy() {
        return ServiceLoader.load(RestrictedRoutePolicy.class)
                .findFirst()
                .orElseGet(DefaultRestrictedRoutePolicy::new);
    }
}
