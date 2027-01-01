package io.devflow.ai.internal.mcp;

import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.api.MyTask;
import io.devflow.ai.api.MyTasks;
import io.devflow.ai.api.TaskCiFailure;
import java.lang.reflect.Type;
import java.util.regex.Pattern;
import org.springframework.ai.tool.execution.ToolCallResultConverter;

/**
 * Plain-text renderings of tool results for AI coding agents (T-035). Tools return these strings through
 * {@link PlainText}, so agents get readable markdown instead of a JSON-escaped string.
 */
public final class McpToolText {

    private McpToolText() {
    }

    public static String ciFailure(CiFailureSummary summary) {
        StringBuilder text = new StringBuilder("CI failure summary for ");
        if (summary.providerRunId() != null) {
            text.append("run ").append(summary.providerRunId());
            if (summary.runAttempt() != null) {
                text.append(" (attempt ").append(summary.runAttempt()).append(')');
            }
        } else {
            text.append("pipeline ").append(summary.pipelineId());
        }
        if (summary.repo() != null) {
            text.append(" in ").append(summary.repo());
        }
        if (summary.commitSha() != null) {
            text.append(" at commit ").append(summary.commitSha());
        }
        if (summary.recordedAt() != null) {
            text.append(" (recorded ").append(summary.recordedAt()).append(')');
        }
        return text.append(":\n").append(summary.summaryMarkdown()).toString();
    }

    /** The summary, the evidence or both. Without a summary the first line says so. */
    public static String taskFailure(TaskCiFailure failure) {
        if (failure.evidence() == null) return ciFailure(failure.summary());
        if (failure.summary() != null) return ciFailure(failure.summary()) + "\n\n" + failure.evidence();
        var text = new StringBuilder("CI failure of run ").append(failure.providerRunId()).append(" (attempt ")
                .append(failure.runAttempt()).append(')');
        if (failure.repo() != null) text.append(" in ").append(oneLine(failure.repo()));
        if (failure.commitSha() != null) text.append(" at commit ").append(failure.commitSha());
        return text.append(". No summary is stored for it yet.\n\n").append(failure.evidence()).toString();
    }

    /**
     * One line per task. Titles and workspace names are user-written, so line breaks and control characters are
     * flattened: a title cannot forge extra task lines in an agent's context.
     *
     * @param scoped whether the call was already limited to one workspace
     */
    public static String myTasks(MyTasks result, boolean scoped) {
        if (result.tasks().isEmpty()) {
            return "No open tasks are assigned to you.";
        }
        StringBuilder text = new StringBuilder();
        text.append(result.tasks().size()).append(result.tasks().size() == 1 ? " open task" : " open tasks")
                .append(" assigned to you, earliest due first:\n");
        for (MyTask task : result.tasks()) {
            text.append("- [").append(task.status()).append("] ").append(oneLine(task.title()))
                    .append(" | due ").append(task.dueDate() == null ? "none" : task.dueDate())
                    .append(" | workspace ")
                    .append(task.workspaceName() == null ? "" : oneLine(task.workspaceName()) + " ")
                    .append('(').append(task.workspaceId()).append(')')
                    .append(" | task ").append(task.taskId())
                    .append(" | key ").append(task.key() == null ? "none" : oneLine(task.key()))
                    .append(" | priority ").append(task.priority() == null ? "none" : task.priority())
                    .append(task.blocked() ? " | blocked" : " | not blocked").append('\n');
        }
        if (result.truncated()) {
            text.append(scoped ? "More open tasks exist than are listed here.\n"
                    : "More open tasks exist; pass a workspaceId to narrow the list.\n");
        }
        return text.toString().stripTrailing();
    }

    static String oneLine(String value) {
        return CONTROL.matcher(value).replaceAll(" ").strip();
    }

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029]+");

    /** Returns a tool's {@code String} result unchanged (Spring AI's default would JSON-encode it). */
    public static final class PlainText implements ToolCallResultConverter {

        @Override
        public String convert(Object result, Type returnType) {
            return result == null ? "" : result.toString();
        }
    }
}
