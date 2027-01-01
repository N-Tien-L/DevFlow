package io.devflow.ai.internal.assistant;

import io.devflow.ai.api.CiAnalysisResponse;
import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskChecklistItem;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Loads what the assistant may know about one task, for a workspace that the caller was already found to belong to.
 * Every value is sanitized and cut. Logs carry IDs only.
 */
@Component
public class TaskAiContextLoader {

    private static final int MAX_COMMENTS = 8;
    private static final int MAX_CHECKLIST_PREVIEW = 30;
    private static final int MAX_CHECKLIST_TITLE = 200;
    private static final Logger log = LoggerFactory.getLogger(TaskAiContextLoader.class);

    private final BoardApi boardApi;
    private final GitCiApi gitCi;
    private final TaskCiSummaryResolver resolver;
    private final CiAnalysisService analyses;
    private final LogSanitizer secrets;

    TaskAiContextLoader(BoardApi boardApi, GitCiApi gitCi, TaskCiSummaryResolver resolver,
            CiAnalysisService analyses, LogSanitizer secrets) {
        this.boardApi = boardApi;
        this.gitCi = gitCi;
        this.resolver = resolver;
        this.analyses = analyses;
        this.secrets = secrets;
    }

    /**
     * @param hasFailure    a stored summary or analysis of a failed run is part of the data
     * @param ciUnavailable the CI data could not be read
     */
    record TaskAiContext(String data, boolean hasFailure, boolean ciUnavailable) {}

    TaskAiContext load(UUID workspaceId, UUID taskId) {
        StringBuilder data = new StringBuilder();
        TaskSummary task;
        try {
            task = boardApi.findTask(taskId).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (task != null) {
            line(data, "Task", task.title(), 300);
            line(data, "Status", task.status(), 80);
            // Without these the model says that a task with a due date has none.
            data.append("Due date (UTC day): ").append(task.dueDate() == null ? "none" : task.dueDate()).append('\n');
            data.append("Current time: ").append(Instant.now().truncatedTo(ChronoUnit.MINUTES)).append('\n');
            if (task.blocked()) {
                data.append("Marked as blocked\n");
            }
        }
        checklist(data, workspaceId, taskId);
        thread(data, workspaceId, taskId);
        boolean hasFailure = false;
        boolean ciUnavailable = false;
        try {
            TaskFailedCiAttempt attempt = resolver.findLatestAttempt(workspaceId, taskId).orElse(null);
            if (attempt != null) {
                hasFailure = failure(data, workspaceId, attempt);
            } else {
                data.append("CI: no failed run is recorded\n");
            }
        } catch (RuntimeException failure) {
            log.warn("CI data could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            data.append("CI: data could not be read\n");
            ciUnavailable = true;
        }
        git(data, workspaceId, taskId);
        return new TaskAiContext(data.toString().strip(), hasFailure, ciUnavailable);
    }

    private boolean failure(StringBuilder data, UUID workspaceId, TaskFailedCiAttempt attempt) {
        line(data, "Failed run repository", attempt.repoName(), 200);
        line(data, "Failed run commit", attempt.commitSha(), 64);
        var summary = analyses.summaryMarkdown(workspaceId, attempt.pipelineId());
        summary.ifPresent(text -> block(data, "CI failure summary", text, 2000));
        var analysis = analyses.stored(workspaceId, attempt.pipelineId());
        analysis.ifPresent(found -> block(data, "Stored analysis", render(found), 3000));
        return summary.isPresent() || analysis.isPresent();
    }

    private static String render(CiAnalysisResponse.Analysis analysis) {
        StringBuilder text = new StringBuilder(analysis.summary());
        for (String step : analysis.steps()) {
            text.append("\n- ").append(step);
        }
        if (analysis.diff() != null) {
            text.append('\n').append(analysis.diff());
        }
        for (String caveat : analysis.caveats()) {
            text.append("\nCaveat: ").append(caveat);
        }
        return text.toString();
    }

    private void checklist(StringBuilder data, UUID workspaceId, UUID taskId) {
        List<TaskChecklistItem> items;
        try {
            items = boardApi.findTaskChecklistItems(workspaceId, taskId);
        } catch (RuntimeException failure) {
            log.warn("Checklist could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            data.append("Checklist: could not be read\n");
            return;
        }
        if (items == null) {
            data.append("Checklist: could not be read\n");
            return;
        }
        if (items.isEmpty()) {
            data.append("Checklist: none\n");
            return;
        }
        data.append("Checklist:\n");
        int shown = Math.min(items.size(), MAX_CHECKLIST_PREVIEW);
        for (int i = 0; i < shown; i++) {
            TaskChecklistItem item = items.get(i);
            String title = item == null ? ""
                    : PromptDefense.taskText(secrets, item.title(), MAX_CHECKLIST_TITLE).replaceAll("\\s+", " ");
            if (title.isEmpty()) {
                title = "(untitled)";
            }
            data.append(item != null && item.done() ? "- [x] " : "- [ ] ").append(title).append('\n');
        }
        if (items.size() > shown) {
            data.append(items.size() - shown).append(" more checklist items not shown\n");
        }
    }

    private void thread(StringBuilder data, UUID workspaceId, UUID taskId) {
        TaskCommentThread thread;
        try {
            thread = boardApi.findTaskCommentThread(workspaceId, taskId, MAX_COMMENTS)
                    .filter(found -> workspaceId.equals(found.workspaceId())).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Comments could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            data.append("Comments: could not be read\n");
            return;
        }
        if (thread == null) {
            return;
        }
        block(data, "Description", thread.description(), 1500);
        List<TaskCommentExcerpt> comments = thread.comments();
        // Newest first as read; oldest first reads like the discussion.
        for (int i = comments.size() - 1; i >= 0; i--) {
            line(data, "Comment", comments.get(i).content(), 300);
        }
    }

    private void git(StringBuilder data, UUID workspaceId, UUID taskId) {
        try {
            var summaries = gitCi.findTaskGitSummaries(workspaceId, List.of(taskId));
            if (summaries == null) {
                return;
            }
            for (TaskGitSummary summary : summaries.items()) {
                if (!taskId.equals(summary.taskId())) {
                    continue;
                }
                data.append("Linked commits: ").append(summary.commitCount()).append('\n');
                if (summary.latestCommit() != null) {
                    line(data, "Latest commit", summary.latestCommit().messagePreview(), 300);
                }
                if (summary.primaryPr() != null) {
                    line(data, "Pull request #" + summary.primaryPr().prNumber(), summary.primaryPr().title(), 300);
                    line(data, "Pull request status", summary.primaryPr().status(), 40);
                }
                if (summary.ci() != null) {
                    line(data, "Latest CI status", summary.ci().status(), 40);
                }
            }
        } catch (RuntimeException failure) {
            log.warn("Git data could not be read for the assistant taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
        }
    }

    private void line(StringBuilder data, String label, String value, int maxChars) {
        String clean = PromptDefense.taskText(secrets, value, maxChars).replaceAll("\\s+", " ");
        if (!clean.isEmpty()) {
            data.append(label).append(": ").append(clean).append('\n');
        }
    }

    private void block(StringBuilder data, String label, String value, int maxChars) {
        String clean = PromptDefense.taskText(secrets, value, maxChars);
        if (!clean.isEmpty()) {
            data.append(label).append(":\n").append(clean).append('\n');
        }
    }
}
