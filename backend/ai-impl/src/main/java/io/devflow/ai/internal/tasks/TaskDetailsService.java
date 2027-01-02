package io.devflow.ai.internal.tasks;

import io.devflow.ai.api.TaskDetails;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.MemberText;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** What one task is about, for a coding agent. Calls no model and never logs what a member wrote. */
@Service
public class TaskDetailsService {
    private static final Logger log = LoggerFactory.getLogger(TaskDetailsService.class);
    private static final int MAX_REFERENCE = 64;
    private static final int MAX_LINE = 300;

    private final WorkspaceMembershipChecker membership;
    private final BoardApi board;
    private final GitCiApi git;
    private final AuthApi auth;
    private final AiProperties properties;
    private final LogSanitizer secrets;

    public TaskDetailsService(WorkspaceMembershipChecker membership, BoardApi board, GitCiApi git, AuthApi auth,
            AiProperties properties, LogSanitizer secrets) {
        this.membership = membership;
        this.board = board;
        this.git = git;
        this.auth = auth;
        this.properties = properties;
        this.secrets = secrets;
    }

    /** @param reference the key or the ID of the task */
    public TaskDetails get(UUID user, UUID workspace, String reference) {
        if (user == null) {
            throw AiApiException.authenticationRequired();
        }
        String wanted = reference == null ? "" : reference.strip();
        if (wanted.isEmpty() || wanted.length() > MAX_REFERENCE) {
            throw AiApiException.badRequest("TASK_REQUIRED", "task must be a task key such as T-013 or a task UUID.");
        }
        membership.requireMember(user, workspace);
        UUID id = uuid(wanted);
        ProjectFacts facts = read("facts", workspace, () -> Objects.requireNonNull(board.findProjectFacts(workspace)));
        Task task = facts.tasks().stream()
                .filter(one -> id == null ? wanted.equalsIgnoreCase(one.key()) : id.equals(one.id())).findFirst()
                .map(found -> task(found, facts))
                .or(() -> beyondFacts(facts, id, workspace))
                .orElseThrow(() -> id == null && isPartial(facts) ? AiApiException.notFound("TASK_NOT_FOUND",
                        "The task was not found among the tasks that could be searched. Pass its task UUID instead.")
                        : notFound());
        return details(workspace, task);
    }

    /** A task that the facts of a very large workspace leave out can still be read by its ID. */
    private Optional<Task> beyondFacts(ProjectFacts facts, UUID id, UUID workspace) {
        if (id == null || !isPartial(facts)) {
            return Optional.empty();
        }
        return read("task", workspace, () -> board.findTask(id)).filter(found -> workspace.equals(found.projectId()))
                .map(this::task);
    }

    private TaskDetails details(UUID workspace, Task task) {
        // The smallest thread that Board gives. Comments are personal and are left out of the answer.
        TaskCommentThread text = read("description", workspace,
                () -> board.findTaskCommentThread(workspace, task.id(), 1))
                .filter(TaskCommentThread::active).orElseThrow(TaskDetailsService::notFound);
        List<TaskChecklistItem> checklist = read("checklist", workspace,
                () -> Objects.requireNonNull(board.findTaskChecklistItems(workspace, task.id())));
        String description = MemberText.block(secrets, text.description());
        boolean cut = description.length() > TaskDetails.MAX_DESCRIPTION;
        Optional<TaskGitSummary> gitSummary = gitOf(workspace, task.id());
        return new TaskDetails(task.id(), task.key(), line(task.title()), task.status(), task.priority(),
                task.points(), task.due(), names(workspace, task.assignees()),
                cut ? AiTextSanitizer.truncate(description, TaskDetails.MAX_DESCRIPTION) : description, cut,
                checklist.stream().limit(TaskDetails.MAX_CHECKLIST)
                        .map(item -> new TaskDetails.Item(line(item.title()), item.done())).toList(),
                checklist.size(), task.blockers(), gitSummary.isPresent(),
                gitSummary.map(TaskGitSummary::primaryPr).map(this::pullRequest).orElse(null));
    }

    private Task task(ProjectFacts.Task found, ProjectFacts facts) {
        Map<UUID, String> titles = facts.tasks().stream().filter(one -> one.title() != null)
                .collect(Collectors.toMap(ProjectFacts.Task::id, ProjectFacts.Task::title, (first, same) -> first));
        return new Task(found.id(), found.key(), found.title(), found.status(), found.priority(), found.points(),
                found.dueAt() == null ? null : LocalDate.ofInstant(found.dueAt(), properties.getDefaultTimeZone()),
                found.assigneeIds(), found.blockers().stream().map(blocker -> new TaskDetails.Blocker(blocker.key(),
                        titles.containsKey(blocker.id()) ? line(titles.get(blocker.id())) : null)).toList());
    }

    private Task task(TaskSummary found) {
        var planning = found.planning();
        return new Task(found.taskId(), planning == null ? null : planning.taskKey(), found.title(), found.status(),
                found.priority() == null ? null : found.priority().name(),
                planning == null ? null : planning.storyPoints(),
                planning == null || planning.dueAt() == null ? found.dueDate()
                        : LocalDate.ofInstant(planning.dueAt(), properties.getDefaultTimeZone()),
                found.assigneeIds(), found.blocked() ? null : List.of());
    }

    /** Empty when Git cannot be read. A task without any link gives a summary without a pull request. */
    private Optional<TaskGitSummary> gitOf(UUID workspace, UUID task) {
        try {
            return Optional.of(git.findTaskGitSummaries(workspace, List.of(task)).items().stream()
                    .filter(found -> task.equals(found.taskId())).findFirst()
                    .orElseGet(() -> new TaskGitSummary(task, 0, null, 0, 0, null, null)));
        } catch (RuntimeException failure) {
            log.warn("Task pull request could not be read workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private TaskDetails.PullRequest pullRequest(TaskGitPrSummary found) {
        return new TaskDetails.PullRequest(found.prNumber(), found.status(), line(found.title()),
                line(found.repositoryName()), line(found.sourceBranch()));
    }

    private List<String> names(UUID workspace, List<UUID> people) {
        if (people.isEmpty()) {
            return List.of();
        }
        var found = read("names", workspace, () -> auth.findUsers(people));
        return people.stream().map(found::get)
                .map(user -> user == null || user.displayName() == null || user.displayName().isBlank()
                        ? "a former member" : line(user.displayName())).toList();
    }

    private String line(String value) {
        return MemberText.line(secrets, value, MAX_LINE);
    }

    private static <T> T read(String what, UUID workspace, Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException failure) {
            log.error("Task {} could not be read workspaceId={} exceptionType={}", what, workspace,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    private static boolean isPartial(ProjectFacts facts) {
        return facts.totalTasks() > facts.tasks().size();
    }

    /** One text for an unknown key, a deleted task and a task of another workspace. */
    private static AiApiException notFound() {
        return AiApiException.notFound("TASK_NOT_FOUND", "The task was not found in this workspace.");
    }

    private static UUID uuid(String value) {
        try {
            return value.length() == 36 ? UUID.fromString(value) : null;
        } catch (IllegalArgumentException key) {
            return null;
        }
    }

    /** @param blockers {@code null} when it is blocked and nobody knows by what */
    private record Task(UUID id, String key, String title, String status, String priority, Integer points,
            LocalDate due, List<UUID> assignees, List<TaskDetails.Blocker> blockers) {
    }
}
