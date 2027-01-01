package io.devflow.ai.internal.ask;

import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.TaskGitSummary;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What one request knows. Everything in this package except the service and the model works on this alone.
 *
 * @param git     by task ID, {@code null} when Git could not be read
 * @param names   display names of the caller and of everybody who has a task
 * @param boardId the only board that counts, {@code null} for the whole workspace
 */
record AskFacts(ProjectFacts project, Map<UUID, TaskGitSummary> git, Map<UUID, String> names, UUID caller,
        UUID boardId, UUID workspaceId, Instant now, ZoneId zone) {

    /** Tasks in scope. */
    List<ProjectFacts.Task> tasks() {
        return project.tasks().stream().filter(task -> boardId == null || boardId.equals(task.boardId())).toList();
    }

    LocalDate today() {
        return now.atZone(zone).toLocalDate();
    }
}
