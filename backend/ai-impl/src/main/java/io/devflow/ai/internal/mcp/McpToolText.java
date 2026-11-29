package io.devflow.ai.internal.mcp;

import io.devflow.ai.api.CiFailureSummary;
import java.lang.reflect.Type;
import org.springframework.ai.tool.execution.ToolCallResultConverter;

/**
 * Plain-text renderings of tool results for AI coding agents (T-035). Tools return these strings through
 * {@link PlainText}, so agents get readable markdown instead of a JSON-escaped string.
 */
public final class McpToolText {

    private McpToolText() {
    }

    public static String ciFailure(CiFailureSummary summary) {
        StringBuilder text = new StringBuilder("CI failure summary for pipeline ").append(summary.pipelineId());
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

    /** Returns a tool's {@code String} result unchanged (Spring AI's default would JSON-encode it). */
    public static final class PlainText implements ToolCallResultConverter {

        @Override
        public String convert(Object result, Type returnType) {
            return result == null ? "" : result.toString();
        }
    }
}
