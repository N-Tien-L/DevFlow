package io.devflow.split;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.CreateBoardRequest;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.UpdateTaskRequest;
import io.devflow.board.internal.BoardApiException;
import io.devflow.board.internal.TaskAssigneeReader;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/** Remote decisions are obtained before the controller starts its local work, and consumed only on this request. */
final class BoardOwnerAccess implements AuthApi {
    static final String SESSION = BoardOwnerAccess.class.getName() + ".session";
    private static final String ACCESS = BoardOwnerAccess.class.getName() + ".access";

    private final SplitRuntimeEndpoints endpoints;
    private final JdbcTemplate jdbc;

    BoardOwnerAccess(SplitRuntimeEndpoints endpoints, JdbcTemplate jdbc) {
        this.endpoints = endpoints;
        this.jdbc = jdbc;
    }

    void preflight(Object[] arguments) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw BoardApiException.unavailable();
        }
        HttpServletRequest request = request();
        var session = session(request);
        String route = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if ("/api/v1/tasks/me".equals(route)) {
            var workspaces = endpoints.listWorkspaces(request, session.expiresAt());
            Instant expiry = verify(workspaces.decision(), session);
            var summaries = workspaces.items().stream()
                    .map(item -> new WorkspaceSummary(item.id(), item.name(), null, null, null))
                    .toList();
            request.setAttribute(ACCESS, new Access(null, expiry, Map.of(), summaries));
            return;
        }

        UUID workspace = workspace(request, arguments);
        var workspaceDecision = endpoints.checkWorkspaceAccess(request, workspace, session.expiresAt());
        if (workspaceDecision.status() == 403) {
            requireNamedWorkspace(request, arguments);
            // Let the domain choose the same forbidden or masked error it uses in the monolith.
            request.setAttribute(ACCESS, new Access(workspace, session.expiresAt(), Map.of(), List.of()));
            return;
        }
        Instant expiry = verify(workspaceDecision, session);
        List<UUID> assignees = assignees(arguments);
        Map<UUID, Boolean> members = Map.of();
        if (!assignees.isEmpty()) {
            var answer = endpoints.checkMembers(request, workspace, assignees, expiry);
            if (answer.decision().status() == 403) {
                requireNamedWorkspace(request, arguments);
                request.setAttribute(ACCESS, new Access(workspace, expiry, Map.of(), List.of()));
                return;
            }
            expiry = verify(answer.decision(), session);
            members = answer.members();
        }
        if (Boolean.FALSE.equals(members.get(session.actorUserId()))) throw BoardApiException.unavailable();
        var checks = new HashMap<>(members);
        checks.put(session.actorUserId(), true);
        request.setAttribute(ACCESS, new Access(workspace, expiry, Map.copyOf(checks), List.of()));
    }

    void requireOpen() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            Instant expiry = request.getAttribute(ACCESS) instanceof Access access
                    ? access.expiresAt() : session(request).expiresAt();
            if (!Instant.now().isBefore(expiry)) throw BoardApiException.unavailable();
        }
    }

    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent event) {
        event.recordDecision(isWorkspaceMember(event.userId(), event.workspaceId()));
    }

    @EventListener
    public void onWorkspaceWrite(WorkspaceWriteAccessRequestedEvent event) {
        event.recordDecision(isWorkspaceMember(session(request()).actorUserId(), event.workspaceId()));
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        Access access = access();
        if (!workspaceId.equals(access.workspaceId())) return false;
        Boolean decision = access.members().get(userId);
        if (decision == null && !access.members().isEmpty()) throw BoardApiException.unavailable();
        return Boolean.TRUE.equals(decision);
    }

    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        if (!userId.equals(session(request()).actorUserId())) throw BoardApiException.unavailable();
        return access().workspaces();
    }

    @Override public Optional<UserSummary> findUser(UUID userId) { throw BoardApiException.unavailable(); }
    @Override public Optional<UUID> findUserIdByGitHubId(long githubUserId) { throw BoardApiException.unavailable(); }

    private Access access() {
        requireOpen();
        if (request().getAttribute(ACCESS) instanceof Access access) {
            return access;
        }
        throw BoardApiException.unavailable();
    }

    private static Instant verify(SplitRuntimeEndpoints.OwnerDecision decision, SplitRuntimeEndpoints.OwnerDecision session) {
        if (decision.status() == 401) throw BoardApiException.authenticationRequired();
        if (decision.status() != 200 || !session.actorUserId().equals(decision.actorUserId())
                || !Instant.now().isBefore(decision.expiresAt())) {
            throw BoardApiException.unavailable();
        }
        return decision.expiresAt();
    }

    /** A denied board, column or task answers like a missing one, before validation or preconditions can differ. */
    private static void requireNamedWorkspace(HttpServletRequest request, Object[] arguments) {
        boolean named = arguments.length > 0 && arguments[0] instanceof CreateBoardRequest
                || request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                        && variables.containsKey("workspaceId");
        if (!named) throw BoardApiException.notFound();
    }

    private UUID workspace(HttpServletRequest request, Object[] arguments) {
        if (arguments.length > 0 && arguments[0] instanceof CreateBoardRequest board) {
            return board.workspaceId();
        }
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables) {
            if (variables.get("workspaceId") instanceof String workspace) return UUID.fromString(workspace);
            if (variables.get("boardId") instanceof String board) {
                return resolve("SELECT workspace_id FROM boards WHERE id=?", board);
            }
            if (variables.get("columnId") instanceof String column) {
                return resolve("SELECT b.workspace_id FROM boards b JOIN columns c ON c.board_id=b.id WHERE c.id=?", column);
            }
            if (variables.get("taskId") instanceof String task) {
                return resolve("""
                        SELECT b.workspace_id FROM tasks t JOIN columns c ON c.id=t.column_id
                        JOIN boards b ON b.id=c.board_id WHERE t.id=?
                        """, task);
            }
        }
        throw BoardApiException.notFound();
    }

    private UUID resolve(String query, String id) {
        try {
            return jdbc.queryForList(query, UUID.class, UUID.fromString(id)).stream()
                    .findFirst().orElseThrow(BoardApiException::notFound);
        } catch (DataAccessException unavailable) {
            throw BoardApiException.unavailable();
        }
    }

    private static List<UUID> assignees(Object[] arguments) {
        for (Object argument : arguments) {
            if (argument instanceof CreateTaskRequest task) {
                return assignees(task.getAssigneeIds(), task.getAssigneeId());
            }
            if (argument instanceof UpdateTaskRequest task) {
                return assignees(task.getAssigneeIds(), task.getAssigneeId());
            }
        }
        return List.of();
    }

    private static List<UUID> assignees(List<UUID> requested, UUID legacy) {
        try {
            return TaskAssigneeReader.normalizeRequestedAssignees(requested, legacy);
        } catch (BoardApiException invalid) {
            // The service validates invalid input in its normal order, including after the version check for PUT.
            return List.of();
        }
    }

    private static SplitRuntimeEndpoints.OwnerDecision session(HttpServletRequest request) {
        if (request.getAttribute(SESSION) instanceof SplitRuntimeEndpoints.OwnerDecision session) {
            return session;
        }
        throw BoardApiException.unavailable();
    }

    private static HttpServletRequest request() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }

    private record Access(UUID workspaceId, Instant expiresAt, Map<UUID, Boolean> members,
                          List<WorkspaceSummary> workspaces) {}
}
