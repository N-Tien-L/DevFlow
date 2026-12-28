package io.devflow.split;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.common.event.TaskWorkspaceCheckRequestedEvent;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.gitci.internal.GitCiRestConfiguration;
import io.devflow.gitci.internal.GitCiReadException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/** Adapts the monolith's local Auth reads to live decisions bound to the owner HTTP request. */
final class GitCiOwnerAccess implements AuthApi, GitCiRestConfiguration.RequestDeadline {
    static final String REQUEST_ACCESS = GitCiOwnerAccess.class.getName() + ".requestAccess";
    private static final Set<String> WORKSPACE_ROLES = Set.of("OWNER", "ADMIN", "MEMBER");
    private final SplitRuntimeEndpoints endpoints;
    private final ScopedReads boardReads;

    GitCiOwnerAccess(SplitRuntimeEndpoints endpoints, ScopedReads boardReads) {
        this.endpoints = endpoints;
        this.boardReads = boardReads;
    }

    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        var request = request();
        var state = state(request);
        UUID workspace = pathWorkspace(request);
        if (workspace == null) throw GitCiReadException.unavailable();
        var decision = authorize(userId, workspace, request, state);
        if (decision.status() == 403) return List.of();
        return List.of(new WorkspaceSummary(workspace, null, null, decision.role(), null));
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        var request = request();
        return authorize(userId, workspaceId, request, state(request)).status() == 200;
    }

    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent request) {
        request.recordDecision(isWorkspaceMember(request.userId(), request.workspaceId()));
    }

    @EventListener
    public void onWriteFence(WorkspaceWriteAccessRequestedEvent event) {
        var request = request();
        var state = state(request);
        if (state.workspace == null || !event.workspaceId().equals(state.workspaceId)) {
            throw GitCiReadException.unavailable();
        }
        requireOpen();
        event.recordDecision(state.workspace.status() == 200);
    }

    @EventListener
    public void onTaskVisibility(TaskWorkspaceCheckRequestedEvent event) {
        event.recordDecision(boardRead("task-visible", event.workspaceId(), event.taskId()));
    }

    boolean boardRead(String operation, UUID workspace, UUID id) {
        var request = request();
        var state = state(request);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || state.workspace == null || state.workspace.status() != 200 || !workspace.equals(state.workspaceId)) {
            throw GitCiReadException.unavailable();
        }
        String value = boardReads.get("board", operation + "/" + workspace + "/" + id,
                Duration.between(Instant.now(), state.workspace.expiresAt()));
        requireOpen();
        return switch (value) {
            case "true" -> true;
            case "false" -> false;
            default -> throw GitCiReadException.unavailable();
        };
    }

    UUID authorizedWorkspace() {
        UUID workspace = state(request()).workspaceId;
        if (workspace == null) throw GitCiReadException.unavailable();
        return workspace;
    }

    @Override
    public Instant expiresAt() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            var state = state(attributes.getRequest());
            return state.workspace != null && state.workspace.status() == 200
                    ? state.workspace.expiresAt() : state.session.expiresAt();
        }
        return Instant.MAX;
    }

    @Override public Optional<UserSummary> findUser(UUID userId) { throw GitCiReadException.unavailable(); }
    @Override public Optional<UUID> findUserIdByGitHubId(long id) { throw GitCiReadException.unavailable(); }

    private SplitRuntimeEndpoints.OwnerDecision authorize(UUID user, UUID workspace, HttpServletRequest request,
            RequestAccess state) {
        UUID expected = state.workspaceId != null ? state.workspaceId : pathWorkspace(request);
        if (!user.equals(state.session.actorUserId()) || expected != null && !workspace.equals(expected)) {
            throw GitCiReadException.unavailable();
        }
        if (state.workspace == null) {
            if (TransactionSynchronizationManager.isActualTransactionActive()) throw GitCiReadException.unavailable();
            var decision = endpoints.checkWorkspaceAccess(request, workspace, state.session.expiresAt());
            if (decision.status() == 401) throw GitCiReadException.authenticationRequired();
            if (decision.status() != 403 && (decision.status() != 200 || !user.equals(decision.actorUserId())
                    || decision.role() == null || !WORKSPACE_ROLES.contains(decision.role()))) {
                throw GitCiReadException.unavailable();
            }
            state.workspace = decision;
            state.workspaceId = workspace;
        }
        requireOpen();
        return state.workspace;
    }

    /** The cluster routes name the workspace in the query or the body, so there the first check binds the request to it. */
    private static UUID pathWorkspace(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                && variables.get("workspaceId") instanceof String id) {
            return UUID.fromString(id);
        }
        return null;
    }

    private static HttpServletRequest request() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }

    private static RequestAccess state(HttpServletRequest request) {
        if (request.getAttribute(REQUEST_ACCESS) instanceof RequestAccess state) return state;
        throw GitCiReadException.unavailable();
    }

    static final class RequestAccess {
        private final SplitRuntimeEndpoints.OwnerDecision session;
        private SplitRuntimeEndpoints.OwnerDecision workspace;
        private UUID workspaceId;

        RequestAccess(SplitRuntimeEndpoints.OwnerDecision session) {
            this.session = session;
        }
    }
}
