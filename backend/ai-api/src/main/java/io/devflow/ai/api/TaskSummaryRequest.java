package io.devflow.ai.api;

import java.util.UUID;

/**
 * Optional request body for {@code POST /api/v1/ai/tasks/{taskId}/summary}.
 *
 * @param workspaceId optional client-supplied workspace hint; if present, verified before task lookup and must match
 *                    the task's real server-resolved workspace
 */
public record TaskSummaryRequest(UUID workspaceId) {

    public static TaskSummaryRequest empty() {
        return new TaskSummaryRequest(null);
    }
}
