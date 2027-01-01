package io.devflow.ai.internal.tasks;

import io.devflow.ai.api.MyTask;
import io.devflow.ai.api.MyTasks;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * "What am I working on" (T-035, design D4): the caller's open assigned tasks, read through {@link AuthApi} (which
 * workspaces) and {@link BoardApi} (their tasks), never through either module's internals. Deterministic, no model
 * call. Any read failure fails the whole call; a partial list would silently hide work.
 */
@Service
public class MyTasksService {

    /** Most tasks returned in one call. */
    public static final int MAX_TASKS = 50;

    static final String DONE = "DONE";

    private static final Logger log = LoggerFactory.getLogger(MyTasksService.class);

    private static final Comparator<MyTask> ORDER = Comparator
            .comparing(MyTask::dueDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(MyTask::workspaceName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(MyTask::title, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(MyTask::taskId);

    private final WorkspaceMembershipChecker membership;
    private final AuthApi authApi;
    private final BoardApi boardApi;
    private final AiProperties properties;

    public MyTasksService(WorkspaceMembershipChecker membership, AuthApi authApi, BoardApi boardApi,
            AiProperties properties) {
        this.membership = membership;
        this.authApi = authApi;
        this.boardApi = boardApi;
        this.properties = properties;
    }

    public MyTasks list(UUID userId, UUID workspaceId) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (workspaceId != null) {
            membership.requireMember(userId, workspaceId);
        }
        List<WorkspaceSummary> workspaces = workspacesOf(userId);
        if (workspaceId != null) {
            String name = workspaces.stream().filter(w -> workspaceId.equals(w.id())).map(WorkspaceSummary::name)
                    .findFirst().orElse(null);
            workspaces = List.of(new WorkspaceSummary(workspaceId, name, null, null, null));
        }

        List<MyTask> open = new ArrayList<>();
        for (WorkspaceSummary workspace : workspaces) {
            for (TaskSummary task : tasksOf(workspace.id())) {
                if (task.assigneeIds().contains(userId) && !DONE.equals(task.status())) {
                    open.add(new MyTask(task.taskId(), task.title(), task.status(), dueDate(task), workspace.id(),
                            workspace.name(), task.planning() == null ? null : task.planning().taskKey(),
                            task.priority() == null ? null : task.priority().name(), task.blocked()));
                }
            }
        }
        open.sort(ORDER);
        boolean truncated = open.size() > MAX_TASKS;
        List<MyTask> page = truncated ? open.subList(0, MAX_TASKS) : open;
        log.info("My tasks listed userId={} workspaces={} openTasks={} truncated={}",
                userId, workspaces.size(), open.size(), truncated);
        return new MyTasks(page, truncated);
    }

    /** The same date as in a project answer that names no time zone. */
    private LocalDate dueDate(TaskSummary task) {
        return task.planning() == null || task.planning().dueAt() == null ? task.dueDate()
                : LocalDate.ofInstant(task.planning().dueAt(), properties.getDefaultTimeZone());
    }

    private List<WorkspaceSummary> workspacesOf(UUID userId) {
        try {
            return Objects.requireNonNullElse(authApi.findWorkspacesForUser(userId), List.of());
        } catch (RuntimeException failure) {
            log.error("Workspaces could not be listed userId={} exceptionType={}",
                    userId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    private List<TaskSummary> tasksOf(UUID workspaceId) {
        try {
            return Objects.requireNonNullElse(boardApi.findTasksByProject(workspaceId), List.of());
        } catch (RuntimeException failure) {
            log.error("Workspace tasks could not be loaded workspaceId={} exceptionType={}",
                    workspaceId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }
}
