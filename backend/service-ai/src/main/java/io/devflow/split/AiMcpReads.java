package io.devflow.split;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What one MCP tool call may read. There is no session here, so Auth is asked by the IDs that the gateway signed. Each
 * workspace is read only after Auth said, during this same call, that the caller belongs to it. A missing answer throws,
 * and the tool then says that it is unavailable.
 */
final class AiMcpReads implements BoardApi, AuthApi, WorkspaceReads {
    private static final Duration READ = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    /** An answer may leave with a membership check that is at most this old. */
    private static final Duration FRESH = Duration.ofMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS);
    /** The only tool that reads names together with the plain task list. */
    private static final String NAMING_TOOL = "queryProject";

    private final ScopedReads reads;
    private final ThreadLocal<Call> current = new ThreadLocal<>();

    AiMcpReads(ScopedReads reads) {
        this.reads = reads;
    }

    /** One tool call, on the one thread that runs it. */
    final class Call implements AutoCloseable {
        private final String tool;
        private final McpToolCaller caller;
        private final Map<UUID, Instant> authorized = new HashMap<>();
        private final Map<UUID, String> names = new HashMap<>();

        private Call(String tool, McpToolCaller caller) {
            this.tool = tool;
            this.caller = caller;
        }

        /** Runs when the answer is ready and before it leaves. */
        void release() {
            for (var check : List.copyOf(authorized.entrySet())) {
                if (Duration.between(check.getValue(), Instant.now()).compareTo(FRESH) > 0) {
                    boolean member;
                    try {
                        member = member(this, check.getKey());
                    } catch (RuntimeException unavailable) {
                        throw AiApiException.membershipCheckUnavailable();
                    }
                    if (!member) throw AiApiException.forbidden();
                }
            }
            if (!Instant.now().isBefore(caller.deadline())) throw AiApiException.membershipCheckUnavailable();
        }

        @Override
        public void close() {
            current.remove();
        }
    }

    Call open(String tool, McpToolCaller caller) {
        var call = new Call(tool, caller);
        current.set(call);
        return call;
    }

    /** Answers the membership question of the shared AI services. No decision means unavailable. */
    void decide(Object question) {
        if (question instanceof WorkspaceMembershipCheckRequestedEvent event
                && event.userId().equals(call().caller.userId())) {
            event.recordDecision(member(call(), event.workspaceId()));
        }
    }

    private boolean member(Call call, UUID workspaceId) {
        Instant asked = Instant.now();
        String answer = get(call, "auth", "member/" + workspaceId + "/" + call.caller.userId());
        boolean member = "true".equals(answer);
        if (!member && !"false".equals(answer)) throw new IllegalStateException("Owner read unavailable");
        if (member) {
            call.authorized.put(workspaceId, asked);
        } else {
            call.authorized.remove(workspaceId);
        }
        return member;
    }

    @Override
    public <T> T read(String owner, String read, UUID workspaceId, String rest, Class<T> type) {
        var call = call();
        if (!call.authorized.containsKey(workspaceId) && !member(call, workspaceId)) {
            throw new IllegalStateException("Workspace not authorized");
        }
        return AiOwnerReads.parse(get(call, owner, read + "/" + workspaceId + (rest.isEmpty() ? "" : "/" + rest)), type);
    }

    private String get(Call call, String owner, String resource) {
        if (reads == null) throw new IllegalStateException("Owner read unavailable");
        Duration left = Duration.between(Instant.now(), call.caller.deadline());
        return reads.get(owner, resource, left.compareTo(READ) < 0 ? left : READ);
    }

    private Call call() {
        var call = current.get();
        if (call == null) throw new IllegalStateException("No tool call on this thread");
        return call;
    }

    /** Whole tasks, or an error: a silently shortened list would make every answer wrong. */
    @Override
    public List<TaskSummary> findTasksByProject(UUID workspaceId) {
        var list = read("board", "ai-tasks", workspaceId, "", AiOwnerReads.BoardTasks.class);
        if (list.total() > list.tasks().size()) throw new IllegalStateException("Too many tasks to answer from");
        var tasks = list.tasks().stream().map(task -> task.summary(workspaceId)).toList();
        if (NAMING_TOOL.equals(call().tool)) {
            readNames(call(), workspaceId, tasks.stream().flatMap(task -> task.assigneeIds().stream())
                    .filter(Objects::nonNull).distinct().toList());
        }
        return tasks;
    }

    /** Read together with the tasks, because the question service takes a failed single name for a missing one. */
    private void readNames(Call call, UUID workspaceId, List<UUID> users) {
        for (int from = 0; from < users.size(); from += SplitAuthHeaders.MAX_BATCH_IDS) {
            var batch = users.subList(from, Math.min(users.size(), from + SplitAuthHeaders.MAX_BATCH_IDS));
            Map<?, ?> names = AiOwnerReads.parse(get(call, "auth", "member-names/" + call.caller.tokenId() + "/"
                    + call.caller.userId() + "/" + workspaceId + "/" + batch.stream().map(UUID::toString).collect(Collectors.joining(","))),
                    Map.class);
            if (names == null || names.size() != batch.size()) throw new IllegalStateException("Owner read unavailable");
            for (UUID user : batch) {
                if (names.get(user.toString()) instanceof String name) call.names.put(user, name);
            }
        }
    }

    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        return Optional.ofNullable(call().names.get(userId)).map(name -> new UserSummary(userId, null, name));
    }

    /** Names of members of the one workspace that this call reads. Somebody who left it has none. */
    @Override
    public Map<UUID, UserSummary> findUsers(Collection<UUID> userIds) {
        var call = call();
        readNames(call, workspace(call), userIds.stream().filter(Objects::nonNull).distinct()
                .filter(user -> !call.names.containsKey(user)).toList());
        var found = new HashMap<UUID, UserSummary>();
        userIds.forEach(id -> findUser(id).ifPresent(user -> found.put(id, user)));
        return found;
    }

    /** A read that names no workspace belongs to the only one that this call was authorized for. */
    private static UUID workspace(Call call) {
        if (call.authorized.size() != 1) throw new IllegalStateException("Workspace not authorized");
        return call.authorized.keySet().iterator().next();
    }

    @Override
    public ProjectFacts findProjectFacts(UUID workspaceId) {
        return read("board", "ai-facts", workspaceId, "", ProjectFacts.class);
    }

    @Override
    public List<TaskChecklistItem> findTaskChecklistItems(UUID workspaceId, UUID taskId) {
        return List.of(read("board", "ai-checklist-items", workspaceId, taskId.toString(), TaskChecklistItem[].class));
    }

    @Override
    public Optional<TaskSummary> findTask(UUID taskId) {
        UUID workspaceId = workspace(call());
        return Optional.ofNullable(read("board", "ai-task", workspaceId, taskId.toString(), AiOwnerReads.BoardTask.class))
                .map(task -> task.summary(workspaceId));
    }

    /** Without the comments: no tool gives them, and naming their authors would cost another read. */
    @Override
    public Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) {
        var thread = read("board", "ai-thread", workspaceId, taskId.toString(), AiOwnerReads.BoardThread.class);
        return Optional.ofNullable(thread).map(found -> new TaskCommentThread(taskId, workspaceId, found.boardId(),
                found.title(), found.description(), found.status(), found.active(), found.total(), found.total() > 0,
                List.of()));
    }

    /** Auth answers only while the access token of this call is live. */
    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        var call = call();
        if (!userId.equals(call.caller.userId())) throw new IllegalStateException("Not the caller");
        var own = AiOwnerReads.parse(get(call, "auth", "mcp-workspaces/" + call.caller.tokenId() + "/" + userId),
                Workspace[].class);
        if (own == null) throw new IllegalStateException("The access token is no longer live");
        return Arrays.stream(own).map(workspace ->
                new WorkspaceSummary(workspace.id(), workspace.name(), null, null, null)).toList();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Workspace(UUID id, String name) {}

    // No tool needs the rest.

    @Override public Optional<TaskContext> findTaskContext(UUID taskId) { throw new UnsupportedOperationException(); }

    @Override public Optional<BoardSummary> findBoard(UUID boardId) { throw new UnsupportedOperationException(); }

    @Override
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        throw new UnsupportedOperationException();
    }

    @Override public List<UUID> findTaskWatcherIds(UUID taskId) { throw new UnsupportedOperationException(); }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
        throw new UnsupportedOperationException();
    }
}
