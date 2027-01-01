package io.devflow.split;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskPlanning;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskSprint;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.event.EventListener;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The Auth decisions, the Board reads and the display names of an AI request. All of them run before or after the
 * provider call, and task content is read only for the workspace that was just authorized. Anything missing or late
 * stays an error, which the services answer with 503.
 */
final class AiOwnerReads implements BoardApi, AuthApi, WorkspaceReads {
    static final String SESSION = AiOwnerReads.class.getName() + ".session";
    private static final String WORKSPACE = AiOwnerReads.class.getName() + ".workspace";
    private static final String NAMES = AiOwnerReads.class.getName() + ".names";
    /** Board ends its query after the same time. */
    private static final Duration DUE_TASKS_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration GET_GIT_TIMEOUT = Duration.ofMillis(700);
    private static final String UNNAMED_MEMBER = "Th\u00e0nh vi\u00ean";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final SplitRuntimeEndpoints endpoints;
    private final ScopedReads reads;

    AiOwnerReads(SplitRuntimeEndpoints endpoints, ScopedReads reads) {
        this.endpoints = endpoints;
        this.reads = reads;
    }

    /** Anything but a current yes or no stays undecided, which the caller treats as unavailable. */
    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent event) {
        var request = request();
        var session = session(request);
        if (!event.userId().equals(session.actorUserId())) return;
        var decision = endpoints.checkWorkspaceAccess(request, event.workspaceId(), session.expiresAt());
        if (decision.status() == 403) {
            event.recordDecision(false);
        } else if (current(decision, session)) {
            request.setAttribute(WORKSPACE, event.workspaceId());
            event.recordDecision(true);
        }
    }

    /** Runs after the model has answered and before anything is sent. */
    void release() {
        var request = request();
        var session = session(request);
        UUID workspace = authorized().orElseThrow(AiApiException::membershipCheckUnavailable);
        var live = endpoints.verifySession(request, Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        requireCurrent(live, session);
        requireMember(request, session, workspace, live.expiresAt());
    }

    /** For work that outlives the gateway's signature. Auth's answer covers the session as well as the membership. */
    void requireAccess(HttpServletRequest request) {
        requireMember(request, session(request), authorized(request).orElseThrow(AiApiException::membershipCheckUnavailable),
                Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
    }

    private void requireMember(HttpServletRequest request, SplitRuntimeEndpoints.OwnerDecision session, UUID workspace,
            Instant deadline) {
        var decision = endpoints.checkWorkspaceAccess(request, workspace, deadline);
        if (decision.status() == 403) throw AiApiException.forbidden();
        requireCurrent(decision, session);
    }

    /** A private read for the workspace the caller was found to belong to, and for no other. */
    @Override
    public <T> T read(String owner, String read, UUID workspaceId, String rest, Class<T> type) {
        if (!authorized().map(workspaceId::equals).orElse(false)) {
            throw new IllegalStateException("Workspace not authorized");
        }
        return parse(reads.get(owner, read + "/" + workspaceId + (rest.isEmpty() ? "" : "/" + rest), timeout(read)), type);
    }

    /** The overview and the facts of a task go without Git rather than miss the gateway's deadline for a GET. */
    private static Duration timeout(String read) {
        return Set.of("project-git", "task-git").contains(read) && "GET".equals(request().getMethod())
                ? GET_GIT_TIMEOUT : READ_TIMEOUT;
    }

    @Override
    public Optional<TaskContext> findTaskContext(UUID taskId) {
        // Identifiers only. The membership check that follows decides whether anything else is read.
        String home = reads.get("board", "task-home/" + taskId);
        if (home.isEmpty()) return Optional.empty();
        String[] parts = home.split(":");
        return Optional.of(new TaskContext(UUID.fromString(parts[0]), UUID.fromString(parts[1]), null,
                Boolean.parseBoolean(parts[2])));
    }

    @Override
    public Optional<TaskSummary> findTask(UUID taskId) {
        UUID workspaceId = authorized().orElseThrow(() -> new IllegalStateException("Workspace not authorized"));
        return Optional.ofNullable(read("board", "ai-task", workspaceId, taskId.toString(), BoardTask.class))
                .map(task -> task.summary(workspaceId));
    }

    @Override
    public Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) {
        BoardThread thread = read("board", "ai-thread", workspaceId, taskId.toString(), BoardThread.class);
        if (thread == null) return Optional.empty();
        var comments = thread.comments().stream().limit(maxComments).toList();
        var names = names(workspaceId, comments.stream().map(BoardComment::authorId)
                .filter(author -> !DeletedUser.ID.equals(author)).toList());
        var excerpts = comments.stream().map(comment -> new TaskCommentExcerpt(comment.id(),
                DeletedUser.ID.equals(comment.authorId()) ? DeletedUser.DISPLAY_NAME
                        : names.getOrDefault(comment.authorId(), UNNAMED_MEMBER),
                comment.content(), comment.createdAt())).toList();
        return Optional.of(new TaskCommentThread(taskId, workspaceId, thread.boardId(), thread.title(),
                thread.description(), thread.status(), thread.active(), thread.total(),
                thread.total() > excerpts.size(), excerpts));
    }

    /** A project or chat answer needs whole tasks and their assignees' names, a task breakdown only the titles. */
    @Override
    public List<TaskSummary> findTasksByProject(UUID workspaceId) {
        String route = request().getRequestURI();
        if (!route.endsWith("/project-query") && !route.startsWith(SplitRuntimeEndpoints.AI_CHAT_PATH)) {
            return Arrays.stream(parse(reads.get("board", "task-titles/" + workspaceId), String[].class))
                    .map(title -> new TaskSummary(null, workspaceId, title, null, null, null))
                    .toList();
        }
        BoardTasks list = read("board", "ai-tasks", workspaceId, "", BoardTasks.class);
        // A silently shortened list would make the answer's counts wrong.
        if (list.total() > list.tasks().size()) throw new IllegalStateException("Too many tasks to answer from");
        List<TaskSummary> tasks = list.tasks().stream().map(task -> task.summary(workspaceId)).toList();
        request().setAttribute(NAMES, names(workspaceId,
                tasks.stream().flatMap(task -> task.assigneeIds().stream()).toList()));
        return tasks;
    }

    /** The facts, and the names of everybody who has a task and of the caller. */
    @Override
    public ProjectFacts findProjectFacts(UUID workspaceId) {
        ProjectFacts facts = read("board", "ai-facts", workspaceId, "", ProjectFacts.class);
        request().setAttribute(NAMES, names(workspaceId, Stream.concat(Stream.of(session(request()).actorUserId()),
                facts.tasks().stream().flatMap(task -> task.assigneeIds().stream())).toList()));
        return facts;
    }

    @Override
    public List<String> findTaskChecklist(UUID workspaceId, UUID taskId) {
        return List.of(read("board", "ai-checklist", workspaceId, taskId.toString(), String[].class));
    }

    @Override
    public List<TaskChecklistItem> findTaskChecklistItems(UUID workspaceId, UUID taskId) {
        return List.of(read("board", "ai-checklist-items", workspaceId, taskId.toString(), TaskChecklistItem[].class));
    }

    /** Only the names read together with the project's tasks. Nothing else of a user exists here. */
    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        return request().getAttribute(NAMES) instanceof Map<?, ?> names && names.get(userId) instanceof String name
                ? Optional.of(new UserSummary(userId, null, name))
                : Optional.empty();
    }

    /** Names of current members. Auth leaves out everybody else and every name that looks like an address. */
    private Map<UUID, String> names(UUID workspaceId, List<UUID> userIds) {
        var wanted = userIds.stream().filter(Objects::nonNull).distinct().toList();
        var names = new HashMap<UUID, String>();
        for (int from = 0; from < wanted.size(); from += SplitAuthHeaders.MAX_BATCH_IDS) {
            var batch = wanted.subList(from, Math.min(wanted.size(), from + SplitAuthHeaders.MAX_BATCH_IDS));
            var answer = endpoints.readMemberNames(request(), workspaceId, batch,
                    Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
            if (answer.decision().status() != 200) throw new IllegalStateException("Owner read unavailable");
            names.putAll(answer.names());
        }
        return names;
    }

    @Override public Optional<BoardSummary> findBoard(UUID boardId) { throw new UnsupportedOperationException(); }

    /**
     * For the deadline-risk scan, which has no request and no user: the due tasks of all workspaces. An answer that
     * breaks any promise of the read is refused as a whole, because a guess would alert the wrong people.
     */
    @Override
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        long first = from.toEpochMilli();
        long last = to.toEpochMilli();
        var page = parse(reads.get("board", "due-tasks/" + first + "/" + last + "/" + limit, DUE_TASKS_TIMEOUT),
                TaskDeadlineCandidate[].class);
        if (page == null || page.length > limit) throw new IllegalStateException("Owner read unavailable");
        var seen = new HashSet<UUID>();
        Instant previous = Instant.ofEpochMilli(first);
        for (var task : page) {
            if (task == null || task.taskId() == null || task.workspaceId() == null || task.assigneeId() == null
                    || task.dueDate() == null || task.statusCategory() == null
                    || task.statusCategory() == ColumnStatusCategory.DONE || !seen.add(task.taskId())
                    || task.dueDate().isBefore(previous) || task.dueDate().isAfter(Instant.ofEpochMilli(last))) {
                throw new IllegalStateException("Owner read unavailable");
            }
            previous = task.dueDate();
        }
        return List.of(page);
    }

    /** For the same scan: whose CI fails now, of at most 50 tasks of one workspace. */
    Set<UUID> failingCi(UUID workspaceId, List<UUID> tasks) {
        String ids = tasks.stream().map(UUID::toString).collect(Collectors.joining(","));
        var answer = parse(reads.get("gitci", "task-git/" + workspaceId + "/" + ids, READ_TIMEOUT),
                TaskGitSummaryBatchResponse.class);
        if (answer == null || !workspaceId.equals(answer.workspaceId())) {
            throw new IllegalStateException("Owner read unavailable");
        }
        return RiskData.failingOf(answer);
    }

    /** Also without a request. Throws unless Auth gave one of its two answers. */
    boolean workspaceExists(UUID workspaceId) {
        return switch (reads.get("auth", "workspace/" + workspaceId)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("Owner read unavailable");
        };
    }

    @Override public List<UUID> findTaskWatcherIds(UUID taskId) { throw new UnsupportedOperationException(); }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        throw new UnsupportedOperationException();
    }

    /** The roles of the caller, and of nobody else. Anything but a current answer throws. */
    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        var request = request();
        var session = session(request);
        if (!session.actorUserId().equals(userId)) throw new IllegalStateException("Not the caller");
        var answer = endpoints.listWorkspaces(request,
                Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        requireCurrent(answer.decision(), session);
        return answer.items().stream()
                .map(item -> new WorkspaceSummary(item.id(), item.name(), null, item.role(), null))
                .toList();
    }

    @Override
    public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
        throw new UnsupportedOperationException();
    }

    static SplitRuntimeEndpoints.OwnerDecision session(HttpServletRequest request) {
        if (request.getAttribute(SESSION) instanceof SplitRuntimeEndpoints.OwnerDecision session) {
            return session;
        }
        throw AiApiException.membershipCheckUnavailable();
    }

    static HttpServletRequest request() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }

    private static Optional<UUID> authorized() {
        return authorized(request());
    }

    static Optional<UUID> authorized(HttpServletRequest request) {
        return request.getAttribute(WORKSPACE) instanceof UUID workspace
                ? Optional.of(workspace) : Optional.empty();
    }

    static <T> T parse(String body, Class<T> type) {
        try {
            return JSON.readValue(body, type);
        } catch (JsonProcessingException malformed) {
            // The parser's message would quote the content, which may not reach a log.
            throw new IllegalStateException("Owner read unavailable");
        }
    }

    private static boolean current(SplitRuntimeEndpoints.OwnerDecision decision,
            SplitRuntimeEndpoints.OwnerDecision session) {
        return decision.status() == 200 && session.actorUserId().equals(decision.actorUserId())
                && Instant.now().isBefore(decision.expiresAt());
    }

    private static void requireCurrent(SplitRuntimeEndpoints.OwnerDecision decision,
            SplitRuntimeEndpoints.OwnerDecision session) {
        if (decision.status() == 401) throw AiApiException.authenticationRequired();
        if (!current(decision, session)) throw AiApiException.membershipCheckUnavailable();
    }

    // Fields this service does not know yet are ignored here, so that Board can be released first the next time.
    @JsonIgnoreProperties(ignoreUnknown = true)
    record BoardTask(UUID id, String title, String status, LocalDate dueDate, List<UUID> assigneeIds,
            TaskPriority priority, boolean blocked, String key, Integer storyPoints, Instant dueAt,
            Instant completedAt, BoardSprint sprint) {
        TaskSummary summary(UUID workspaceId) {
            return new TaskSummary(id, workspaceId, title, status, null, dueDate, assigneeIds, priority, blocked,
                    new TaskPlanning(key, storyPoints, dueAt, completedAt, sprint == null ? null
                            : new TaskSprint(sprint.id, sprint.name, sprint.status, sprint.startDate, sprint.endDate)));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BoardSprint(UUID id, String name, String status, LocalDate startDate, LocalDate endDate) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record BoardTasks(int total, List<BoardTask> tasks) {}

    private record BoardThread(UUID boardId, String title, String description, String status, boolean active,
            int total, List<BoardComment> comments) {}

    private record BoardComment(UUID id, UUID authorId, String content, Instant createdAt) {}
}
