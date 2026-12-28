package io.devflow.split.contract.auth;

import io.devflow.split.contract.route.ServiceOwner;
import java.util.Set;

/**
 * Authorized private synchronous caller-to-owner operations (design.md §2, §5, Appendix A).
 *
 * <p>Auth calls Board only for the {@code default-board} scoped read, which is not an operation of this list.
 * {@code findWorkspaceAuditSlice} remains closed. Any caller/operation pair not listed here is denied by default.
 */
public enum InternalCallerOperation {
    AUTH_VERIFY_SESSION(ServiceOwner.AUTH, Set.of("gateway", "board", "gitci", "ai", "notification")),
    AUTH_VERIFY_PAT_MCP(ServiceOwner.AUTH, Set.of("gateway", "ai")),
    AUTH_CHECK_WORKSPACE_MEMBERSHIP(ServiceOwner.AUTH, Set.of("board", "gitci", "ai", "notification")),
    AUTH_CHECK_WRITE_ACCESS(ServiceOwner.AUTH, Set.of("board", "gitci", "ai", "notification")),
    AUTH_LIST_WORKSPACES_FOR_USER(ServiceOwner.AUTH, Set.of("board", "gitci", "notification")),
    AUTH_FIND_USERS_BATCH(ServiceOwner.AUTH, Set.of("board", "ai")),
    AUTH_FIND_USER_BY_GITHUB_ID(ServiceOwner.AUTH, Set.of("gitci")),
    BOARD_FIND_BOARD(ServiceOwner.BOARD, Set.of("gitci", "notification")),
    BOARD_FIND_TASK(ServiceOwner.BOARD, Set.of("ai", "notification")),
    BOARD_FIND_TASK_CONTEXT(ServiceOwner.BOARD, Set.of("notification")),
    BOARD_FIND_TASK_CONTEXTS_BATCH(ServiceOwner.BOARD, Set.of("notification")),
    BOARD_FIND_TASK_WATCHERS(ServiceOwner.BOARD, Set.of("notification"));

    private final ServiceOwner owner;
    private final Set<String> permittedCallers;

    InternalCallerOperation(ServiceOwner owner, Set<String> permittedCallers) {
        this.owner = owner;
        this.permittedCallers = permittedCallers;
    }

    public ServiceOwner owner() {
        return owner;
    }

    public Set<String> permittedCallers() {
        return permittedCallers;
    }

    public boolean isPermittedCaller(String callerService) {
        return callerService != null && permittedCallers.contains(callerService);
    }
}
