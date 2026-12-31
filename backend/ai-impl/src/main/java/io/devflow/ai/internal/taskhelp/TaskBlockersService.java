package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.api.TaskBlockers;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.taskhelp.TaskHelpCalls.Counted;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Answers what blocks a task from facts alone. */
@Service
public class TaskBlockersService {
    private static final Logger log = LoggerFactory.getLogger(TaskBlockersService.class);

    private final TaskHelpCalls calls;
    private final BoardApi board;
    private final GitCiApi git;
    private final Clock clock;

    @Autowired
    TaskBlockersService(TaskHelpCalls calls, BoardApi board, GitCiApi git) {
        this(calls, board, git, Clock.systemUTC());
    }

    TaskBlockersService(TaskHelpCalls calls, BoardApi board, GitCiApi git, Clock clock) {
        this.calls = calls;
        this.board = board;
        this.git = git;
        this.clock = clock;
    }

    public TaskBlockers blockers(UUID user, UUID taskId) {
        return calls.run("blockers", user, taskId,
                workspace -> new Counted<>(blockersOf(workspace, taskId), "success"));
    }

    private TaskBlockers blockersOf(UUID workspace, UUID taskId) {
        ProjectFacts facts = facts(workspace);
        Map<UUID, ProjectFacts.Task> tasks = facts.tasks().stream()
                .collect(Collectors.toMap(ProjectFacts.Task::id, Function.identity()));
        boolean cut = facts.totalTasks() > tasks.size();
        ProjectFacts.Task task = tasks.get(taskId);
        if (task == null) {
            // Without a cut it was deleted or archived a moment ago.
            throw cut ? tooLarge() : AiApiException.forbidden();
        }
        if ("DONE".equals(task.status())) {
            return new TaskBlockers(taskId, true, true, List.of(), false, null, false, false, null);
        }
        var blockedBy = new ArrayList<TaskBlockers.Task>();
        for (ProjectFacts.Blocker blocker : task.blockers()) {
            ProjectFacts.Task found = tasks.get(blocker.id());
            if (found != null) {
                blockedBy.add(new TaskBlockers.Task(found.id(), found.key(), found.title(), found.boardId(),
                        found.status()));
            } else if (cut) {
                throw tooLarge();
            }
        }
        boolean gitKnown = true;
        TaskGitSummary activity = null;
        try {
            activity = git.findTaskGitSummaries(workspace, List.of(taskId)).items().stream()
                    .filter(item -> taskId.equals(item.taskId())).findFirst().orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Git facts of a task could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            gitKnown = false;
        }
        boolean overdue = task.dueAt() != null && task.dueAt().isBefore(clock.instant());
        return new TaskBlockers(taskId, false, gitKnown, blockedBy, overdue, overdue ? task.dueAt() : null,
                task.assigneeIds().isEmpty(), ciFailed(activity), openPr(activity));
    }

    private ProjectFacts facts(UUID workspace) {
        try {
            return board.findProjectFacts(workspace);
        } catch (RuntimeException failure) {
            log.error("Project facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    /** The same rule as {@code FilterEngine.isCiFailed}: a result of an earlier commit does not count. */
    private static boolean ciFailed(TaskGitSummary git) {
        return git != null && git.ci() != null && "FAILED".equals(git.ci().status())
                && !git.ci().staleForLatestCommit();
    }

    /** GitCI puts an open pull request before all others. */
    private static TaskBlockers.PullRequest openPr(TaskGitSummary git) {
        TaskGitPrSummary pr = git == null ? null : git.primaryPr();
        return pr == null || !"OPEN".equals(pr.status()) ? null
                : new TaskBlockers.PullRequest(pr.prNumber(), pr.title(), pr.url());
    }

    private static AiApiException tooLarge() {
        return AiApiException.conflict("AI_PROJECT_TOO_LARGE", "This workspace has too many tasks to search here.");
    }
}
