package io.devflow.ai.api;

import java.util.List;
import java.util.UUID;

/**
 * Reply to a {@link TaskPlanRequest}. Nothing is created; the user reviews the tasks and Board saves them.
 *
 * @param similar       for SIMILAR: unfinished or finished tasks with nearly the same title, found without a model
 * @param questions     for QUESTIONS: one to three, when the request is too vague to plan
 * @param tasks         for TASKS: one to six
 * @param partialSearch true when the workspace has more tasks than were searched for similar ones
 */
public record TaskPlan(Kind kind, List<Similar> similar, List<String> questions, List<Task> tasks,
        boolean partialSearch) {

    public enum Kind { SIMILAR, QUESTIONS, TASKS }

    public TaskPlan withPartialSearch(boolean partial) {
        return new TaskPlan(kind, similar, questions, tasks, partial);
    }

    /** @param status TODO, IN_PROGRESS, IN_REVIEW or DONE */
    public record Similar(UUID id, String key, String title, UUID boardId, String boardName, String status) {
    }

    /** @param priority LOW, MEDIUM, HIGH or URGENT. Points are never guessed. */
    public record Task(String title, String description, String priority, List<String> checklist) {
    }
}
