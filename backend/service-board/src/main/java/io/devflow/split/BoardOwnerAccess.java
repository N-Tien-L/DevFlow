package io.devflow.split;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.AutomationActionConfig;
import io.devflow.board.api.AutomationTriggerConfig;
import io.devflow.board.api.BoardBulkActionRequest;
import io.devflow.board.api.BoardBulkActionType;
import io.devflow.board.api.CreateAutomationRuleRequest;
import io.devflow.board.api.CreateBoardRequest;
import io.devflow.board.api.CreateRecurringTaskRequest;
import io.devflow.board.api.CreateTaskCommentRequest;
import io.devflow.board.api.CreateTaskFromTemplateRequest;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.PlannedTasksRequest;
import io.devflow.board.api.UpdateTaskRequest;
import io.devflow.board.internal.BoardApiException;
import io.devflow.board.internal.BoardExportService;
import io.devflow.board.internal.TaskAssigneeReader;
import io.devflow.board.internal.dto.PatchAutomationRuleRequest;
import io.devflow.board.internal.dto.PatchRecurringTaskRequest;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.transport.TaskAlertPayloads;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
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
    private static final String PRESENCE = "/api/v1/boards/{boardId}/presence";
    private static final String RULE = "/api/v1/boards/{boardId}/automation-rules/{ruleId}";
    /**
     * Every write that can start an automation rule, with the way from its path to the board. Sprints, the backlog,
     * schedules, estimates, comments, archiving and draft saving never reach the engine.
     */
    private static final Map<String, RuleBoard> RULE_WRITES = Map.of(
            "POST /api/v1/columns/{columnId}/tasks", RuleBoard.COLUMN,
            "POST /api/v1/columns/{columnId}/tasks/from-template", RuleBoard.COLUMN,
            "PUT /api/v1/tasks/{taskId}", RuleBoard.TASK,
            "PATCH /api/v1/tasks/{taskId}/move", RuleBoard.TASK,
            "PATCH /api/v1/tasks/{taskId}/checklist-items/{itemId}", RuleBoard.TASK,
            "DELETE /api/v1/tasks/{taskId}/checklist-items/{itemId}", RuleBoard.TASK,
            "POST /api/v1/boards/{boardId}/bulk-actions", RuleBoard.BOARD,
            "POST /api/v1/boards/{boardId}/planned-tasks", RuleBoard.BOARD);
    private static final String ACCESS = BoardOwnerAccess.class.getName() + ".access";
    private static final String EXPORT_DEADLINE = BoardOwnerAccess.class.getName() + ".exportDeadline";
    private static final String NAMES_FAILURE = BoardOwnerAccess.class.getName() + ".namesFailure";
    /** Heap one export may use for its text. A plain ASCII board reaches it at 12M characters. */
    private static final long MAX_EXPORT_BYTES = 36_000_000;

    private final SplitRuntimeEndpoints endpoints;
    private final JdbcTemplate jdbc;
    private final Function<UUID, List<UUID>> viewers;

    /** {@code viewers} takes a board and returns the users in its presence. */
    BoardOwnerAccess(SplitRuntimeEndpoints endpoints, JdbcTemplate jdbc, Function<UUID, List<UUID>> viewers) {
        this.endpoints = endpoints;
        this.jdbc = jdbc;
        this.viewers = viewers;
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
                    .map(item -> new WorkspaceSummary(item.id(), item.name(), null, item.role(), null))
                    .toList();
            request.setAttribute(ACCESS, new Access(null, expiry, Map.of(), summaries));
            return;
        }

        UUID workspace = workspace(request, route, arguments);
        var workspaceDecision = endpoints.checkWorkspaceAccess(request, workspace, session.expiresAt());
        if (workspaceDecision.status() == 403) {
            requireNamedWorkspace(request, arguments);
            // Let the domain choose the same forbidden or masked error it uses in the monolith.
            request.setAttribute(ACCESS, new Access(workspace, session.expiresAt(), Map.of(), List.of()));
            return;
        }
        Instant expiry = verify(workspaceDecision, session);
        String role = workspaceDecision.role();
        if (!SplitRuntimeEndpoints.isKnownWorkspaceRole(role)) throw BoardApiException.unavailable();
        List<UUID> required = PRESENCE.equals(route) ? otherViewers(request, session.actorUserId())
                : namedUsers(arguments);
        var ruleOnly = new LinkedHashSet<>(ruleUsers(request, route));
        ruleOnly.remove(session.actorUserId());
        required.forEach(ruleOnly::remove);
        var members = new HashMap<UUID, Boolean>();
        for (var batch : batches(required)) {
            var answer = endpoints.checkMembers(request, workspace, batch, expiry);
            if (answer.decision().status() == 403) {
                denyMember(request, workspace, expiry, arguments);
                return;
            }
            expiry = verify(answer.decision(), session);
            members.putAll(answer.members());
        }
        // Nobody here is named by the request itself. As in the monolith, a rule whose assignee cannot be checked is
        // recorded as failed and the user's own change stays. These calls get half of the time that is left, so that
        // an Auth that hangs leaves the rest for the change.
        Instant ruleDeadline = expiry.minus(Duration.between(Instant.now(), expiry).dividedBy(2));
        for (var batch : batches(List.copyOf(ruleOnly))) {
            var answer = endpoints.checkMembers(request, workspace, batch, ruleDeadline);
            int status = answer.decision().status();
            if (status == 401) throw BoardApiException.authenticationRequired();
            if (status == 403) {
                denyMember(request, workspace, expiry, arguments);
                return;
            }
            if (status != 200) break;
            if (!session.actorUserId().equals(answer.decision().actorUserId())) throw BoardApiException.unavailable();
            members.putAll(answer.members());
        }
        if (Boolean.FALSE.equals(members.get(session.actorUserId()))) throw BoardApiException.unavailable();
        var checks = new HashMap<>(members);
        checks.put(session.actorUserId(), true);
        var scopedWorkspace = new WorkspaceSummary(workspace, null, null, role, null);
        request.setAttribute(ACCESS, new Access(workspace, expiry, Map.copyOf(checks), List.of(scopedWorkspace)));
        if (isExport(request)) {
            requireExportable(request, arguments);
            // Loading and rendering run to the gateway's deadline. release() authorizes again before any byte leaves.
            request.setAttribute(EXPORT_DEADLINE,
                    endpoints.verifyGateway(request, Instant.now().plusSeconds(60)).expiresAt());
        }
    }

    /** Auth stopped counting the acting user as a member between two calls. */
    private static void denyMember(HttpServletRequest request, UUID workspace, Instant expiry, Object[] arguments) {
        requireNamedWorkspace(request, arguments);
        request.setAttribute(ACCESS, new Access(workspace, expiry, Map.of(), List.of()));
    }

    private static List<List<UUID>> batches(List<UUID> users) {
        var batches = new ArrayList<List<UUID>>();
        for (int start = 0; start < users.size(); start += SplitAuthHeaders.MAX_BATCH_IDS) {
            batches.add(users.subList(start, Math.min(start + SplitAuthHeaders.MAX_BATCH_IDS, users.size())));
        }
        return batches;
    }

    /** Runs after a read has produced its answer and before the answer is written. */
    void release() {
        HttpServletRequest request = request();
        if (request.getAttribute(NAMES_FAILURE) instanceof BoardApiException failed) throw failed;
        if (!isExport(request)) return;
        var session = session(request);
        var live = endpoints.verifySession(request, Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        if (live.status() == 401) throw BoardApiException.authenticationRequired();
        if (live.status() != 200) throw BoardApiException.unavailable();
        var decision = endpoints.checkWorkspaceAccess(request, access().workspaceId(), live.expiresAt());
        if (decision.status() == 403) throw BoardApiException.notFound();
        verify(decision, session);
    }

    /** People whom only a stored rule names. Without an answer about them the rule fails, not the request. */
    private List<UUID> ruleUsers(HttpServletRequest request, String route) {
        String write = request.getMethod() + " " + route;
        RuleBoard board = RULE_WRITES.get(write);
        if (board == null && !("PATCH " + RULE).equals(write)) return List.of();
        if (!(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables)) {
            throw BoardApiException.unavailable();
        }
        try {
            return board == null
                    ? RuleAssignees.ofRule(jdbc, id(variables, "boardId"), id(variables, "ruleId"))
                    : RuleAssignees.ofBoard(jdbc, board.expression, id(variables, board.variable));
        } catch (DataAccessException unavailable) {
            throw BoardApiException.unavailable();
        }
    }

    private static UUID id(Map<?, ?> variables, String name) {
        return UUID.fromString((String) variables.get(name));
    }

    /** The presence read shows other people, so it needs an answer about each of them as well. */
    private List<UUID> otherViewers(HttpServletRequest request, UUID actor) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                && variables.get("boardId") instanceof String board) {
            return viewers.apply(UUID.fromString(board)).stream().filter(user -> !user.equals(actor)).toList();
        }
        throw BoardApiException.unavailable();
    }

    void requireOpen() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            Instant expiry = request.getAttribute(EXPORT_DEADLINE) instanceof Instant deadline ? deadline
                    : request.getAttribute(ACCESS) instanceof Access access
                            ? access.expiresAt() : session(request).expiresAt();
            if (!Instant.now().isBefore(expiry)) throw BoardApiException.unavailable();
        }
    }

    /** Refuses before anything is loaded: the whole document is held in memory here and in the gateway. */
    private void requireExportable(HttpServletRequest request, Object[] arguments) {
        boolean includeArchived = arguments.length == 3 && Boolean.TRUE.equals(arguments[2]);
        UUID board = (UUID) arguments[0];
        Long bytes;
        try {
            // Never less than the text needs: up to two bytes a character (four for an emoji) in the heap,
            // plus its UTF-8 form in the document, where CSV doubles every quote.
            // A name of 255 characters takes up to 765 bytes for each assignment.
            bytes = jdbc.queryForObject("""
                    WITH exported AS (
                        SELECT t.id, t.title, c.name
                        FROM tasks t JOIN columns c ON c.id=t.column_id
                        WHERE c.board_id=? AND (? OR NOT t.is_archived)
                        ORDER BY c.position, c.id, t.position, t.id LIMIT ?),
                    texts AS (
                        SELECT title AS value FROM exported
                        UNION ALL SELECT name FROM exported
                        UNION ALL SELECT coalesce(v.text_value, v.select_value, repeat('0', 20))
                            FROM exported e JOIN task_custom_field_values v ON v.task_id=e.id
                        UNION ALL SELECT l.name
                            FROM exported e JOIN task_tag_mappings m ON m.task_id=e.id
                            JOIN task_tags l ON l.id=m.tag_id)
                    SELECT coalesce(sum(length(value) + 2 * octet_length(value)
                                        + length(value) - length(replace(value, '"', ''))), 0)
                         + 800 * (SELECT count(*) FROM exported e JOIN task_assignees a ON a.task_id=e.id)
                    FROM texts
                    """, Long.class, board, includeArchived, BoardExportService.MAX_EXPORT_TASKS);
        } catch (DataAccessException unavailable) {
            throw BoardApiException.unavailable();
        }
        if (bytes == null || bytes > MAX_EXPORT_BYTES) throw BoardApiException.exportTooLarge();
    }

    private static boolean isExport(HttpServletRequest request) {
        return String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
                .startsWith("/api/v1/boards/{boardId}/export/");
    }

    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent event) {
        if (RequestContextHolder.getRequestAttributes() == null) return; // a job: BoardJobAccess answers
        event.recordDecision(isWorkspaceMember(event.userId(), event.workspaceId()));
    }

    @EventListener
    public void onWorkspaceWrite(WorkspaceWriteAccessRequestedEvent event) {
        if (RequestContextHolder.getRequestAttributes() == null) return; // a job: BoardJobAccess answers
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

    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        return Optional.ofNullable(findUsers(List.of(userId)).get(userId));
    }

    @Override
    public Map<UUID, UserSummary> findUsers(Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) return Map.of();
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw BoardApiException.unavailable();
        var ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();

        var request = request();
        if (!isExport(request)) return readNames(request, ids, access().expiresAt());
        // The export service swallows a failed lookup and would print placeholders, so release() refuses it.
        try {
            var gateway = endpoints.verifyGateway(request,
                    Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
            if (gateway.status() != 200) throw BoardApiException.unavailable();
            return readNames(request, ids, gateway.expiresAt());
        } catch (BoardApiException failed) {
            request.setAttribute(NAMES_FAILURE, failed);
            throw failed;
        }
    }

    private Map<UUID, UserSummary> readNames(HttpServletRequest request, List<UUID> ids, Instant expiry) {
        var session = session(request);
        var access = access();
        if (access.workspaceId() == null) throw BoardApiException.unavailable();
        if (!Boolean.TRUE.equals(access.members().get(session.actorUserId()))) throw BoardApiException.notFound();

        var resolved = new HashMap<UUID, UserSummary>();
        int batchSize = SplitAuthHeaders.MAX_BATCH_IDS;
        for (int start = 0; start < ids.size(); start += batchSize) {
            var batch = ids.subList(start, Math.min(start + batchSize, ids.size()));
            var names = endpoints.readMemberNames(request, access.workspaceId(), batch, expiry);
            expiry = verify(names.decision(), session);
            names.names().forEach((id, name) -> resolved.put(id, new UserSummary(id, null, name)));
        }
        request.setAttribute(ACCESS, new Access(access.workspaceId(), expiry, access.members(), access.workspaces()));
        return Map.copyOf(resolved);
    }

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

    private UUID workspace(HttpServletRequest request, String route, Object[] arguments) {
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
            if (variables.get("sprintId") instanceof String sprint) {
                return resolve("SELECT b.workspace_id FROM sprints s JOIN boards b ON b.id=s.board_id WHERE s.id=?", sprint);
            }
            if (route != null && route.startsWith("/api/v1/attachments/") && variables.get("id") instanceof String attachment) {
                return resolve("""
                        SELECT b.workspace_id FROM task_attachments a JOIN tasks t ON t.id=a.task_id
                        JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                        WHERE a.id=? AND a.workspace_id=b.workspace_id
                        """, attachment);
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

    /** Assignees or mentioned users: everyone the request names who must be a member of the workspace. */
    private static List<UUID> namedUsers(Object[] arguments) {
        for (Object argument : arguments) {
            if (argument instanceof CreateTaskRequest task) {
                return assignees(task.getAssigneeIds(), task.getAssigneeId());
            }
            if (argument instanceof UpdateTaskRequest task) {
                return assignees(task.getAssigneeIds(), task.getAssigneeId());
            }
            if (argument instanceof CreateRecurringTaskRequest task) {
                return assignees(null, task.assigneeId());
            }
            if (argument instanceof PatchRecurringTaskRequest task) {
                return assignees(null, task.assigneeId());
            }
            if (argument instanceof CreateTaskFromTemplateRequest task) {
                return assignees(null, task.getAssigneeId());
            }
            if (argument instanceof PlannedTasksRequest plan) {
                return plan.tasks().stream().map(PlannedTasksRequest.Task::assigneeId).filter(Objects::nonNull)
                        .distinct().toList();
            }
            if (argument instanceof BoardBulkActionRequest bulk && bulk.action() == BoardBulkActionType.ASSIGN) {
                return assignees(bulk.assigneeIds(), bulk.assigneeId());
            }
            if (argument instanceof CreateAutomationRuleRequest rule) {
                return ruleUsers(rule.triggerConfig(), rule.actionConfig());
            }
            if (argument instanceof PatchAutomationRuleRequest rule) {
                return ruleUsers(rule.triggerConfig(), rule.actionConfig());
            }
            if (argument instanceof CreateTaskCommentRequest comment) {
                return mentions(comment.mentions());
            }
        }
        return List.of();
    }

    private static List<UUID> ruleUsers(AutomationTriggerConfig trigger, AutomationActionConfig action) {
        return Stream.of(trigger == null ? null : trigger.assigneeId(), action == null ? null : action.assigneeId())
                .filter(Objects::nonNull).distinct().toList();
    }

    private static List<UUID> mentions(List<CreateTaskCommentRequest.MentionSelection> requested) {
        if (requested == null) return List.of();
        var users = requested.stream().filter(Objects::nonNull)
                .map(CreateTaskCommentRequest.MentionSelection::userId).filter(Objects::nonNull).distinct().toList();
        // The service refuses a longer, incomplete or repeated list before it asks for a membership.
        return requested.size() > TaskAlertPayloads.MAX_MENTIONS || users.size() != requested.size() ? List.of() : users;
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

    private enum RuleBoard {
        BOARD("boardId", "?"),
        COLUMN("columnId", "(SELECT board_id FROM columns WHERE id=?)"),
        TASK("taskId", "(SELECT c.board_id FROM tasks t JOIN columns c ON c.id=t.column_id WHERE t.id=?)");

        private final String variable;
        private final String expression;

        RuleBoard(String variable, String expression) {
            this.variable = variable;
            this.expression = expression;
        }
    }

    private record Access(UUID workspaceId, Instant expiresAt, Map<UUID, Boolean> members,
                          List<WorkspaceSummary> workspaces) {}
}
